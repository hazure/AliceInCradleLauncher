package com.aliceincradle.launcher.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.lifecycle.ViewModel
import com.aliceincradle.launcher.display.GameDisplayActivity
import com.aliceincradle.launcher.bridge.DownloadCoordinator
import com.aliceincradle.launcher.bridge.GameSourceResolver
import com.aliceincradle.launcher.bridge.ResolveOutcome
import com.aliceincradle.launcher.bridge.ShortCodeCacheStore
import com.aliceincradle.launcher.capability.AicpEngineProvider
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.GameRuntimeProvider
import com.aliceincradle.launcher.capability.RuntimeDepsManifestRepository
import com.aliceincradle.launcher.capability.RuntimeProvisionerProvider
import com.aliceincradle.launcher.capability.StoragePathProvider as CapabilityStoragePathProvider
import com.aliceincradle.launcher.data.AboutConfig
import com.aliceincradle.launcher.data.AboutConfigRepository
import com.aliceincradle.launcher.data.AboutPageState
import com.aliceincradle.launcher.data.AppLanguage
import com.aliceincradle.launcher.data.AppSettingsSnapshot
import com.aliceincradle.launcher.data.AppUpdateChecker
import com.aliceincradle.launcher.data.EnvVarValidationResult
import com.aliceincradle.launcher.data.RuntimeBackendPreference
import com.aliceincradle.launcher.data.SettingsManager
import com.aliceincradle.launcher.data.ThemeMode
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
import com.aliceincradle.launcher.logging.AppLogger
import com.aliceincradle.launcher.runtime.AICPClient
import com.aliceincradle.launcher.runtime.AicpApplySummary
import com.aliceincradle.launcher.runtime.AicpEnvelopeParser
import com.aliceincradle.launcher.runtime.CatalogInstallRouter
import com.aliceincradle.launcher.runtime.CatalogSourceRouter
import com.aliceincradle.launcher.runtime.CloudPatchEntry
import com.aliceincradle.launcher.runtime.EnvironmentManager
import com.aliceincradle.launcher.runtime.EnvironmentResetResult
import com.aliceincradle.launcher.runtime.BionicAicrGameRuntimeBackend
import com.aliceincradle.launcher.runtime.FexWineGameRuntimeBackend
import com.aliceincradle.launcher.runtime.ComponentReadinessSnapshot
import com.aliceincradle.launcher.runtime.ComponentReadinessState
import com.aliceincradle.launcher.runtime.EnvironmentReadinessReport
import com.aliceincradle.launcher.runtime.FexWineRuntimeConfig
import com.aliceincradle.launcher.runtime.GameInstallScanner
import com.aliceincradle.launcher.runtime.GameRuntimeBackend
import com.aliceincradle.launcher.runtime.GameRuntimeBackendRegistry
import com.aliceincradle.launcher.runtime.GameScanResult
import com.aliceincradle.launcher.runtime.InstalledGameInstance
import com.aliceincradle.launcher.runtime.LaunchTargetConfig
import com.aliceincradle.launcher.runtime.ModPatchRepository
import com.aliceincradle.launcher.runtime.OverallEnvironmentState
import com.aliceincradle.launcher.runtime.RuntimeAutoProvisioner
import com.aliceincradle.launcher.runtime.RuntimeComponentId
import com.aliceincradle.launcher.runtime.RuntimeLaunchRequest
import com.aliceincradle.launcher.runtime.SafeUninstallManager
import com.aliceincradle.launcher.runtime.SafeUninstallResult
import com.aliceincradle.launcher.runtime.SourceDownloadStrategy
import com.aliceincradle.launcher.runtime.UnityPlayerLogScanner
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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

object AiclRoutes {
    const val HOME = "home"
    const val DOWNLOAD = "download"
    const val LOG = "log"
    const val MORE = "more"
    const val ENV_CONFIG = "env_config"
    const val SETTINGS = "settings"
    const val ABOUT = "about"
}

enum class MainTab(val label: String, val route: String) {
    HOME("主页", AiclRoutes.HOME),
    DOWNLOAD("下载", AiclRoutes.DOWNLOAD),
    LOG("日志", AiclRoutes.LOG),
    MORE("更多", AiclRoutes.MORE)
}

enum class SecondaryRoute(val route: String) {
    ENV_CONFIG(AiclRoutes.ENV_CONFIG),
    SETTINGS(AiclRoutes.SETTINGS),
    ABOUT(AiclRoutes.ABOUT)
}

enum class MoreDestination {
    MENU,
    SETTINGS,
    ABOUT
}

data class VersionOverviewState(
    val gameVersion: String = "未安装",
    val wineVersion: String = "the412-v19-proton-11.0-3 (Bionic)",
    val dxvkVersion: String = "v3.2",
    val fexVersion: String = "ARM64EC / FEX-2611.1",
    val modFrameworkVersion: String = "AICP",
    val localAicpVersion: String = "1.0.0a",
    val cloudAicpVersion: String = "1.0.0a",
    val hasAicpUpdate: Boolean = false,
    val aicpChangelog: String = "",
    val isChecking: Boolean = false,
    val checkProgressPercent: Int = 100,
    val checkStageLabel: String = ""
)

enum class AicpPatchPhase {
    IDLE,
    RUNNING,
    SUCCESS,
    ERROR
}

data class AicpPatchUiState(
    val phase: AicpPatchPhase = AicpPatchPhase.IDLE,
    val progressPercent: Int = 0,
    val progressDetail: String = "",
    val summaryMessage: String? = null,
    val errorMessage: String? = null,
    val snackbarMessage: String? = null,
    val snackbarToken: Long = 0L
)

enum class GameLaunchPhase {
    IDLE,
    PREPARING,
    RUNNING,
    EXITED,
    FAILED
}

data class GameRuntimeUiState(
    val phase: GameLaunchPhase = GameLaunchPhase.IDLE,
    val isConsoleVisible: Boolean = false,
    val isLogPanelExpanded: Boolean = true,
    val displayKind: String? = null,
    val framebufferPath: String? = null,
    val displaySocketPath: String? = null,
    val inputSocketPath: String? = null,
    val displaySessionId: String = "",
    val displayTransport: String? = null,
    val isDisplayActive: Boolean = false,
    val backendName: String = "",
    val exitCode: Int? = null,
    val statusMessage: String? = null,
    val logs: List<String> = emptyList(),
    val snackbarMessage: String? = null,
    val snackbarToken: Long = 0L
)

sealed interface PendingEnvironmentAction {
    data class ApplyPatch(
        val manifestPath: String?,
        val gameDir: String?,
        val dryRun: Boolean,
        val patchEntry: CloudPatchEntry? = null
    ) : PendingEnvironmentAction

    data class LaunchGame(
        val gameDirOverride: File?,
        val executableOverride: File?,
        val envOverrides: Map<String, String>
    ) : PendingEnvironmentAction

    data object InitOnly : PendingEnvironmentAction
}

data class ModRegistryUiState(
    val isSyncing: Boolean = false,
    val patches: List<CloudPatchEntry> = emptyList(),
    val selectedPatchId: String? = null,
    val statusMessage: String = ModPatchRepository.EMPTY_STATE_MESSAGE,
    val fallbackUsed: Boolean = false
)

data class EnvironmentProvisionUiState(
    val overallState: OverallEnvironmentState = OverallEnvironmentState.UNINITIALIZED,
    val components: List<ComponentReadinessSnapshot> = listOf(
        ComponentReadinessSnapshot(RuntimeComponentId.AICP, ComponentReadinessState.UNINITIALIZED, "未初始化"),
        ComponentReadinessSnapshot(RuntimeComponentId.WINE, ComponentReadinessState.UNINITIALIZED, "未初始化"),
        ComponentReadinessSnapshot(RuntimeComponentId.DXVK, ComponentReadinessState.UNINITIALIZED, "未初始化")
    ),
    val isProvisioning: Boolean = false,
    val isResetting: Boolean = false,
    val showResetConfirmDialog: Boolean = false,
    val currentStageLabel: String = "",
    val progressPercent: Int = 0,
    val errorMessage: String? = null,
    val pendingConfirmAction: PendingEnvironmentAction? = null,
    val missingComponentNames: List<String> = emptyList(),
    val snackbarMessage: String? = null,
    val snackbarToken: Long = 0L
)

data class MainUiState(
    val selectedTab: MainTab = MainTab.HOME,
    val moreDestination: MoreDestination = MoreDestination.MENU,
    val secondaryRoute: SecondaryRoute? = null,
    val downloadPage: DownloadPageState = DownloadPageState(),
    val aboutPage: AboutPageState = AboutPageState(),
    val aicpPatch: AicpPatchUiState = AicpPatchUiState(),
    val gameRuntime: GameRuntimeUiState = GameRuntimeUiState(),
    val environmentProvision: EnvironmentProvisionUiState = EnvironmentProvisionUiState(),
    val modRegistry: ModRegistryUiState = ModRegistryUiState(),
    val versionOverview: VersionOverviewState = VersionOverviewState(),
    val cacheSizeBytes: Long = 0L
)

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
    private val aicpClientOverride: AICPClient? = null,
    private val gameRuntimeBackendOverride: GameRuntimeBackend? = null,
    private val runtimeProvisionerOverride: RuntimeAutoProvisioner? = null,
    private val modPatchRepositoryOverride: ModPatchRepository? = null,
    private val storagePathProviderOverride: CapabilityStoragePathProvider? = null,
    private val settingsManagerOverride: SettingsManager? = null,
    private val unityPlayerLogProbeDelayMs: Long = 10_000L
) : ViewModel() {
    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    @Volatile
    private var appContext: Context? = null
    private var hasLoadedContext = false
    private val workerScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val extractMutex = Mutex()
    private var catalogFetchJob: Job? = null
    private var updateCheckJob: Job? = null
    private var gameLaunchJob: Job? = null
    private var provisionJob: Job? = null
    @Volatile
    private var activeGameBackend: GameRuntimeBackend? = null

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
        if (runtimeProvisionerOverride != null) {
            refreshEnvironmentReadiness()
        }
        if (modPatchRepositoryOverride != null) {
            refreshLocalModManifests()
        }

        if (autoFetchCatalog) {
            refreshDownloadCatalog()
        }
    }

    private var activeSettingsManager: SettingsManager = settingsManagerOverride ?: SettingsManager()
    private val _settings = MutableStateFlow(activeSettingsManager.current)
    val settings: StateFlow<AppSettingsSnapshot> = _settings.asStateFlow()
    private var stopGameReceiver: BroadcastReceiver? = null

    fun attachContext(appContext: Context) {
        val appCtx = appContext.applicationContext
        this.appContext = appCtx
        registerStopGameReceiverIfNeeded(appCtx)
        if (settingsManagerOverride == null) {
            activeSettingsManager = SettingsManager(appCtx)
            SettingsManager.globalInstance = activeSettingsManager
            _settings.value = activeSettingsManager.current
        } else {
            SettingsManager.globalInstance = activeSettingsManager
        }
        initializeAboutConfigAndChannel(context = appCtx)
        refreshEnvironmentReadiness()
        refreshLocalModManifests()
        refreshVersionOverview()
        refreshCacheSize()
        if (hasLoadedContext) return
        hasLoadedContext = true
        if (autoFetchCatalog) {
            refreshDownloadCatalog()
        }
    }

    private fun registerStopGameReceiverIfNeeded(appCtx: Context) {
        if (stopGameReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == GameDisplayActivity.ACTION_STOP_GAME) {
                    stopGame()
                }
            }
        }
        val filter = IntentFilter(GameDisplayActivity.ACTION_STOP_GAME)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appCtx.registerReceiver(receiver, filter)
            }
            stopGameReceiver = receiver
        }.onFailure { t ->
            AppLogger.w("AICL_RUNTIME", "Failed registering GameDisplayActivity stop receiver", t)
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
            ?: "0.1.3e"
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
        val receiver = stopGameReceiver
        stopGameReceiver = null
        if (receiver != null) {
            runCatching { appContext?.unregisterReceiver(receiver) }.onFailure { t ->
                AppLogger.w("AICL_RUNTIME", "Failed unregistering GameDisplayActivity stop receiver", t)
            }
        }
        val backend = activeGameBackend
        activeGameBackend = null
        if (backend != null) {
            Thread({
                runCatching { backend.stop() }.onFailure { t ->
                    AppLogger.w("AICL_RUNTIME", "Failed stopping active game backend on ViewModel clear", t)
                }
            }, "aicl-stop-on-clear").apply {
                isDaemon = true
                start()
            }
        }
        provisionJob?.cancel()
        gameLaunchJob?.cancel()
        downloadQueueManager.close()
        workerScope.cancel()
        super.onCleared()
    }

    fun selectTab(tab: MainTab) {
        _uiState.update { state ->
            val nextMore = if (tab == MainTab.MORE && state.selectedTab == MainTab.MORE) {
                MoreDestination.MENU
            } else {
                state.moreDestination
            }
            state.copy(selectedTab = tab, moreDestination = nextMore)
        }
    }

    fun openMoreDestination(destination: MoreDestination) {
        _uiState.update { it.copy(selectedTab = MainTab.MORE, moreDestination = destination) }
    }

    fun navigateBackInMore(): Boolean {
        if (_uiState.value.moreDestination == MoreDestination.MENU) return false
        _uiState.update { it.copy(moreDestination = MoreDestination.MENU) }
        return true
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
                val storageProvider = appContext?.let { CapabilityStoragePathProvider(it) }
                val reconciledItems = fetched.map { item ->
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
                    fallbackVersion = item.version.takeIf { it.isNotBlank() } ?: "latest"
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
                val rawResolvedName = target.fileName.ifBlank { urlFileName.ifBlank { "${target.id}$fallbackExt" } }
                val resolvedName = sanitizeDownloadFileName(rawResolvedName, "${target.id}$fallbackExt")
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
                    val rawFileName = outcome.source.fileName.ifBlank {
                        target.fileName.ifBlank { "${target.id}.7z" }
                    }
                    val fileName = sanitizeDownloadFileName(rawFileName, "${target.id}.7z")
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
        return extractMutex.withLock {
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
                val targetDir = withContext(ioDispatcher) {
                    CatalogInstallRouter.installItemPayload(
                        item = item,
                        payloadFile = fallbackFile,
                        storageProvider = storageProvider,
                        fallbackVersion = item.version.takeIf { it.isNotBlank() } ?: "latest",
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
                        }
                    )
                }

                val isGameInstall = item.categoryEnum == CatalogCategory.VANILLA_GAME ||
                    item.categoryEnum == CatalogCategory.MODPACK
                if (isGameInstall && context != null) {
                    val scanResult = GameInstallScanner.scan(targetDir)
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
                val successMsg = if (isGameInstall) {
                    "游戏解压校验通过，已落盘至：${targetDir.absolutePath}"
                } else {
                    "资源校验通过，已安装至：${targetDir.absolutePath}"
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
                Result.failure(t)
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
        return extractMutex.withLock {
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
    }

    fun consumePendingExternalUrl() {
        _acquisitionState.update { state ->
            state.copy(pendingExternalUrl = null)
        }
    }

    fun consumeAicpSnackbar() {
        _uiState.update { state ->
            state.copy(aicpPatch = state.aicpPatch.copy(snackbarMessage = null))
        }
    }

    fun selectPatchEntry(patchId: String) {
        _uiState.update { state ->
            state.copy(modRegistry = state.modRegistry.copy(selectedPatchId = patchId))
        }
    }

    fun syncCloudMods() {
        if (_uiState.value.modRegistry.isSyncing) return
        val repo = resolveModPatchRepository()
        if (repo == null) {
            _uiState.update { state ->
                state.copy(
                    modRegistry = state.modRegistry.copy(
                        isSyncing = false,
                        statusMessage = ModPatchRepository.EMPTY_STATE_MESSAGE
                    )
                )
            }
            return
        }
        _uiState.update { state ->
            state.copy(
                modRegistry = state.modRegistry.copy(
                    isSyncing = true,
                    statusMessage = "正在同步云端模组..."
                )
            )
        }
        workerScope.launch {
            try {
                val result = repo.syncMods()
                _uiState.update { state ->
                    val currentSelected = state.modRegistry.selectedPatchId
                    val nextSelected = if (result.entries.any { it.id == currentSelected }) {
                        currentSelected
                    } else {
                        result.entries.firstOrNull()?.id
                    }
                    state.copy(
                        modRegistry = ModRegistryUiState(
                            isSyncing = false,
                            patches = result.entries,
                            selectedPatchId = nextSelected,
                            statusMessage = result.diagnosticMessage,
                            fallbackUsed = result.fallbackUsed
                        ),
                        aicpPatch = state.aicpPatch.copy(
                            snackbarMessage = result.diagnosticMessage,
                            snackbarToken = state.aicpPatch.snackbarToken + 1L
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = "同步模组异常：${t.message ?: t.javaClass.simpleName}"
                AppLogger.e("AICL_MOD_SYNC", msg, t)
                _uiState.update { state ->
                    state.copy(
                        modRegistry = state.modRegistry.copy(
                            isSyncing = false,
                            statusMessage = ModPatchRepository.EMPTY_STATE_MESSAGE
                        ),
                        aicpPatch = state.aicpPatch.copy(
                            snackbarMessage = msg,
                            snackbarToken = state.aicpPatch.snackbarToken + 1L
                        )
                    )
                }
            }
        }
    }

    fun applyPatchEntry(
        entry: CloudPatchEntry,
        gameDir: String? = null,
        dryRun: Boolean = false
    ) {
        selectPatchEntry(entry.id)
        applyAicpPatchInternal(
            manifestPath = null,
            gameDir = gameDir,
            dryRun = dryRun,
            patchEntry = entry,
            skipReadinessCheck = false
        )
    }

    fun applyAicpPatch(
        manifestPath: String? = null,
        gameDir: String? = null,
        dryRun: Boolean = false
    ) {
        applyAicpPatchInternal(
            manifestPath = manifestPath,
            gameDir = gameDir,
            dryRun = dryRun,
            patchEntry = null,
            skipReadinessCheck = false
        )
    }

    private fun applyAicpPatchInternal(
        manifestPath: String?,
        gameDir: String?,
        dryRun: Boolean,
        patchEntry: CloudPatchEntry?,
        skipReadinessCheck: Boolean
    ) {
        if (_uiState.value.aicpPatch.phase == AicpPatchPhase.RUNNING ||
            _uiState.value.environmentProvision.isProvisioning
        ) {
            return
        }
        if (!skipReadinessCheck && shouldInterceptWithReadinessCheck(hasActionOverride = aicpClientOverride != null)) {
            val report = checkAndPublishReadiness()
            if (report != null && !report.isReady) {
                promptAutoProvision(
                    action = PendingEnvironmentAction.ApplyPatch(manifestPath, gameDir, dryRun, patchEntry),
                    report = report
                )
                return
            }
        }
        val client = aicpClientOverride
            ?: (AppCapabilities.registry.resolve(CapabilityType.AICP_ENGINE) as? AicpEngineProvider)?.client()
        if (client == null) {
            val msg = "AICP 补丁引擎尚未初始化完成，请点击「初始化运行环境」自动补齐"
            _uiState.update { state ->
                state.copy(
                    aicpPatch = state.aicpPatch.copy(
                        phase = AicpPatchPhase.IDLE,
                        errorMessage = null,
                        snackbarMessage = msg,
                        snackbarToken = state.aicpPatch.snackbarToken + 1L
                    )
                )
            }
            return
        }

        val ctx = appContext
        val resolvedGameDir = gameDir?.trim()?.takeIf { it.isNotEmpty() }
            ?: ctx?.let { context ->
                GameInstallScanner.loadActiveInstance(context)?.installDirPath
                    ?.takeIf { File(it).isDirectory }
                    ?: CapabilityStoragePathProvider(context).gamesDir
                        .listFiles { file -> file.isDirectory }
                        ?.firstOrNull()
                        ?.absolutePath
            }
        if (resolvedGameDir.isNullOrBlank()) {
            val msg = "未检测到已安装的游戏目录，请先下载或导入游戏"
            _uiState.update { state ->
                state.copy(
                    aicpPatch = state.aicpPatch.copy(
                        phase = AicpPatchPhase.ERROR,
                        errorMessage = msg,
                        snackbarMessage = msg,
                        snackbarToken = state.aicpPatch.snackbarToken + 1L
                    )
                )
            }
            return
        }

        val explicitManifest = manifestPath?.trim()?.takeIf { it.isNotEmpty() }
        val modRepo = resolveModPatchRepository()
        val chosenEntry: CloudPatchEntry? = if (explicitManifest != null) {
            null
        } else {
            patchEntry
                ?: _uiState.value.modRegistry.let { reg ->
                    reg.patches.firstOrNull { it.id == reg.selectedPatchId } ?: reg.patches.firstOrNull()
                }
                ?: modRepo?.scanLocalManifests()?.firstOrNull()
        }

        if (explicitManifest == null && chosenEntry == null) {
            val emptyMsg = ModPatchRepository.EMPTY_STATE_MESSAGE
            _uiState.update { state ->
                state.copy(
                    aicpPatch = state.aicpPatch.copy(
                        phase = AicpPatchPhase.IDLE,
                        errorMessage = null,
                        summaryMessage = null,
                        snackbarMessage = emptyMsg,
                        snackbarToken = state.aicpPatch.snackbarToken + 1L
                    ),
                    modRegistry = state.modRegistry.copy(statusMessage = emptyMsg)
                )
            }
            return
        }

        _uiState.update { state ->
            state.copy(
                aicpPatch = state.aicpPatch.copy(
                    phase = AicpPatchPhase.RUNNING,
                    progressPercent = 0,
                    progressDetail = if (chosenEntry != null) "正在准备 ${chosenEntry.name} 清单..." else "正在启动 AICP 引擎...",
                    summaryMessage = null,
                    errorMessage = null
                )
            )
        }

        workerScope.launch {
            val resolvedAssets = try {
                if (explicitManifest != null) {
                    com.aliceincradle.launcher.runtime.ResolvedPatchAssets(manifestFile = File(explicitManifest))
                } else {
                    val entry = chosenEntry!!
                    if (modRepo != null) {
                        val assets = modRepo.ensurePatchAssetsReady(entry) { pct, stage ->
                            _uiState.update { state ->
                                state.copy(
                                    aicpPatch = state.aicpPatch.copy(
                                        progressPercent = (pct / 3).coerceIn(0, 33),
                                        progressDetail = stage
                                    )
                                )
                            }
                        }
                        // Cache localManifestPath back into the UI list so subsequent runs are instant.
                        _uiState.update { state ->
                            val updatedList = state.modRegistry.patches.map { item ->
                                if (item.id == entry.id) {
                                    item.copy(
                                        localManifestPath = assets.manifestFile.absolutePath,
                                        localPackagePath = assets.packageFile?.absolutePath ?: item.localPackagePath
                                    )
                                } else {
                                    item
                                }
                            }
                            state.copy(modRegistry = state.modRegistry.copy(patches = updatedList))
                        }
                        assets
                    } else {
                        val localPath = entry.localManifestPath?.takeIf { it.isNotBlank() }
                            ?: throw IOException("无法下载 ${entry.name} 清单：仓库未初始化")
                        com.aliceincradle.launcher.runtime.ResolvedPatchAssets(manifestFile = File(localPath))
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val errMsg = "获取补丁清单失败：${t.message ?: t.javaClass.simpleName}"
                AppLogger.e("AICL_AICP", errMsg, t)
                _uiState.update { state ->
                    state.copy(
                        aicpPatch = state.aicpPatch.copy(
                            phase = AicpPatchPhase.ERROR,
                            errorMessage = errMsg,
                            snackbarMessage = errMsg,
                            snackbarToken = state.aicpPatch.snackbarToken + 1L
                        )
                    )
                }
                return@launch
            }

            val envelope = client.apply(
                manifestPath = resolvedAssets.manifestFile.absolutePath,
                gameDir = resolvedGameDir,
                dryRun = dryRun,
                packagePath = resolvedAssets.packageFile?.absolutePath,
                onProgress = { update ->
                    _uiState.update { state ->
                        state.copy(
                            aicpPatch = state.aicpPatch.copy(
                                progressPercent = update.percent,
                                progressDetail = update.detail.ifBlank { "${update.percent}%" }
                            )
                        )
                    }
                }
            )
            if (envelope.success) {
                val summary: AicpApplySummary? = AicpEnvelopeParser.parseApplySummary(envelope)
                val summaryText = if (summary != null) {
                    "补丁 ${summary.patchId} v${summary.patchVersion} 应用成功（变更 ${summary.changedCount} 项，耗时 ${summary.durationMs}ms）"
                } else {
                    "补丁应用成功"
                }
                _uiState.update { state ->
                    state.copy(
                        aicpPatch = state.aicpPatch.copy(
                            phase = AicpPatchPhase.SUCCESS,
                            progressPercent = 100,
                            progressDetail = "完成",
                            summaryMessage = summaryText,
                            errorMessage = null,
                            snackbarMessage = summaryText,
                            snackbarToken = state.aicpPatch.snackbarToken + 1L
                        )
                    )
                }
            } else {
                val errDetail = envelope.error
                val errText = buildString {
                    append(errDetail?.message ?: "补丁应用失败")
                    if (!errDetail?.code.isNullOrBlank()) {
                        append(" [").append(errDetail?.code).append(']')
                    }
                }
                AppLogger.w(
                    "AICL_AICP",
                    "AICP apply failed",
                    null,
                    "code" to (errDetail?.code ?: "UNKNOWN"),
                    "details" to (errDetail?.details ?: "")
                )
                _uiState.update { state ->
                    state.copy(
                        aicpPatch = state.aicpPatch.copy(
                            phase = AicpPatchPhase.ERROR,
                            errorMessage = errText,
                            snackbarMessage = errText,
                            snackbarToken = state.aicpPatch.snackbarToken + 1L
                        )
                    )
                }
            }
        }
    }

    fun openRuntimeConsole() {
        consumePendingGameCrashLog()
        _uiState.update { state ->
            state.copy(gameRuntime = state.gameRuntime.copy(isConsoleVisible = true))
        }
    }

    fun consumePendingGameCrashLog() {
        val crashFile = storagePathProviderOverride?.gameCrashLogFile
            ?: appContext?.let { CapabilityStoragePathProvider(it).gameCrashLogFile }
            ?: return
        val crashText = GameCrashLogStore.consumeCrashLog(crashFile) ?: return
        appendRuntimeLog("[GAME_CRASH] 检测到上次 :game 进程异常退出堆栈：")
        crashText.lineSequence().forEach { line ->
            if (line.isNotBlank()) {
                appendRuntimeLog("[GAME_CRASH] $line")
            }
        }
    }

    fun dismissRuntimeConsole() {
        _uiState.update { state ->
            state.copy(gameRuntime = state.gameRuntime.copy(isConsoleVisible = false))
        }
    }

    fun clearRuntimeLogs() {
        _uiState.update { state ->
            state.copy(gameRuntime = state.gameRuntime.copy(logs = emptyList()))
        }
    }

    fun toggleRuntimeLogPanel() {
        _uiState.update { state ->
            state.copy(
                gameRuntime = state.gameRuntime.copy(
                    isLogPanelExpanded = !state.gameRuntime.isLogPanelExpanded
                )
            )
        }
    }

    fun consumeRuntimeSnackbar() {
        _uiState.update { state ->
            state.copy(gameRuntime = state.gameRuntime.copy(snackbarMessage = null))
        }
    }

    fun stopGame() {
        val backend = activeGameBackend
        val launchJob = gameLaunchJob
        if (backend != null) {
            appendRuntimeLog("[STOP] 正在请求停止游戏进程...")
        }
        workerScope.launch(ioDispatcher) {
            if (backend != null) {
                try {
                    backend.stop()
                } catch (t: Throwable) {
                    AppLogger.w("AICL_RUNTIME", "Failed stopping game backend", t)
                    appendRuntimeLog("[ERROR] 停止进程异常: ${t.message}")
                }
            }
            launchJob?.cancel()
        }
    }

    fun launchGame(
        gameDirOverride: File? = null,
        executableOverride: File? = null,
        envOverrides: Map<String, String> = emptyMap()
    ) {
        launchGameInternal(
            gameDirOverride = gameDirOverride,
            executableOverride = executableOverride,
            envOverrides = envOverrides,
            skipReadinessCheck = false
        )
    }

    private fun launchGameInternal(
        gameDirOverride: File?,
        executableOverride: File?,
        envOverrides: Map<String, String>,
        skipReadinessCheck: Boolean
    ) {
        val currentPhase = _uiState.value.gameRuntime.phase
        if (currentPhase == GameLaunchPhase.PREPARING || currentPhase == GameLaunchPhase.RUNNING) {
            openRuntimeConsole()
            return
        }
        if (_uiState.value.environmentProvision.isProvisioning) {
            return
        }
        if (!skipReadinessCheck && shouldInterceptWithReadinessCheck(hasActionOverride = gameRuntimeBackendOverride != null)) {
            val report = checkAndPublishReadiness()
            if (report != null && !report.isReady) {
                promptAutoProvision(
                    action = PendingEnvironmentAction.LaunchGame(gameDirOverride, executableOverride, envOverrides),
                    report = report
                )
                return
            }
        }

        val preferredBackendId = when (activeSettingsManager.current.runtimeBackend) {
            RuntimeBackendPreference.BIONIC_AICR -> BionicAicrGameRuntimeBackend.BACKEND_ID
            RuntimeBackendPreference.PROOT_FEX -> FexWineGameRuntimeBackend.BACKEND_ID
        }
        val backend = gameRuntimeBackendOverride
            ?: GameRuntimeBackendRegistry.listBackends()
                .firstOrNull { it.backendId == preferredBackendId && it.isAvailable() }
            ?: (AppCapabilities.registry.resolve(CapabilityType.GAME_RUNTIME) as? GameRuntimeProvider)?.backend()
            ?: GameRuntimeBackendRegistry.resolveBestBackend()
        if (backend == null) {
            val msg = "未找到可用的游戏运行时后端"
            _uiState.update { state ->
                state.copy(
                    gameRuntime = state.gameRuntime.copy(
                        phase = GameLaunchPhase.FAILED,
                        isConsoleVisible = true,
                        statusMessage = msg,
                        logs = appendBoundedLog(state.gameRuntime.logs, "[ERROR] $msg"),
                        snackbarMessage = msg,
                        snackbarToken = state.gameRuntime.snackbarToken + 1L
                    )
                )
            }
            return
        }

        val ctx = appContext
        val storagePaths = ctx?.let { CapabilityStoragePathProvider(it) }
        val activeInstance = ctx?.let { GameInstallScanner.loadActiveInstance(it) }
        val resolvedGameDir = gameDirOverride
            ?: activeInstance?.installDirPath?.let(::File)?.takeIf { it.isDirectory }
            ?: storagePaths?.gamesDir?.listFiles { file -> file.isDirectory }?.firstOrNull()

        if (resolvedGameDir == null || !resolvedGameDir.isDirectory) {
            val msg = "未检测到已安装的游戏目录，请先下载或导入游戏本体"
            _uiState.update { state ->
                state.copy(
                    gameRuntime = state.gameRuntime.copy(
                        phase = GameLaunchPhase.FAILED,
                        isConsoleVisible = true,
                        backendName = backend.displayName,
                        statusMessage = msg,
                        logs = appendBoundedLog(state.gameRuntime.logs, "[ERROR] $msg"),
                        snackbarMessage = msg,
                        snackbarToken = state.gameRuntime.snackbarToken + 1L
                    )
                )
            }
            return
        }

        val runtimeCfg = storagePaths?.let { FexWineRuntimeConfig.loadFromFile(it.runtimeConfigFile) }
            ?: FexWineRuntimeConfig()
        val resolvedExe = executableOverride
            ?: activeInstance?.let { File(resolvedGameDir, it.executableRelativePath) }?.takeIf { it.isFile }
            ?: findCandidateExecutable(resolvedGameDir, runtimeCfg.targetExecutableCandidates)
            ?: File(resolvedGameDir, runtimeCfg.targetExecutableCandidates.firstOrNull() ?: LaunchTargetConfig().defaultExecutableName)

        activeGameBackend = backend
        _uiState.update { state ->
            state.copy(
                gameRuntime = GameRuntimeUiState(
                    phase = GameLaunchPhase.PREPARING,
                    isConsoleVisible = true,
                    backendName = backend.displayName,
                    exitCode = null,
                    statusMessage = "正在初始化运行环境 (${backend.displayName})...",
                    logs = listOf("[INFO] 准备启动: ${resolvedExe.name} (后端: ${backend.displayName})"),
                    snackbarToken = state.gameRuntime.snackbarToken
                )
            )
        }

        gameLaunchJob = workerScope.launch {
            var activeWinePrefixDir: File? = storagePathProviderOverride?.winePrefixDir ?: storagePaths?.winePrefixDir
            var unityLogProbeJob: Job? = null
            try {
                _uiState.update { state ->
                    state.copy(
                        gameRuntime = state.gameRuntime.copy(
                            phase = GameLaunchPhase.RUNNING,
                            statusMessage = "游戏运行中 (${resolvedExe.name})"
                        )
                    )
                }
                unityLogProbeJob = launch {
                    if (unityPlayerLogProbeDelayMs > 0L) {
                        delay(unityPlayerLogProbeDelayMs)
                    }
                    val targetPrefix = activeWinePrefixDir
                    val summary = UnityPlayerLogScanner.scanSummary(
                        winePrefixDir = targetPrefix,
                        maxLines = UnityPlayerLogScanner.DEFAULT_MAX_LINES
                    )
                    if (summary != null) {
                        appendRuntimeLog(
                            "[UNITY] 检测到 Unity Player.log (${summary.file.absolutePath})，前 ${summary.lines.size} 行摘要："
                        )
                        summary.lines.forEach { logLine ->
                            appendRuntimeLog("[UNITY] $logLine")
                        }
                    } else {
                        appendRuntimeLog("[UNITY] 启动 10 秒后未在 WINEPREFIX 下检测到非空 Player.log")
                    }
                }
                val mergedEnvOverrides = LinkedHashMap<String, String>()
                activeSettingsManager.current.toEffectiveEnvMap().forEach { (k, v) ->
                    if (k.isNotBlank() && k !in SettingsManager.PROTECTED_ENV_KEYS) {
                        mergedEnvOverrides[k] = v
                    }
                }
                mergedEnvOverrides.putAll(envOverrides)
                val result = backend.launch(
                    RuntimeLaunchRequest(
                        gameRootDir = resolvedGameDir,
                        executableFile = resolvedExe,
                        envOverrides = mergedEnvOverrides,
                        onLog = { line -> appendRuntimeLog(line) },
                        onDisplayStateChanged = { descriptor ->
                            if (descriptor.winePrefixDir != null) {
                                activeWinePrefixDir = descriptor.winePrefixDir
                            }
                            _uiState.update { state ->
                                state.copy(
                                    gameRuntime = state.gameRuntime.copy(
                                        displayKind = descriptor.kind,
                                        framebufferPath = descriptor.framebufferFile?.absolutePath,
                                        displaySocketPath = descriptor.displaySocketPath,
                                        inputSocketPath = descriptor.inputSocketPath,
                                        displaySessionId = descriptor.sessionId,
                                        displayTransport = descriptor.transport,
                                        isDisplayActive = descriptor.isActive
                                    )
                                )
                            }
                        }
                    )
                )
                val finalPhase = if (result.success) GameLaunchPhase.EXITED else GameLaunchPhase.FAILED
                _uiState.update { state ->
                    state.copy(
                        gameRuntime = state.gameRuntime.copy(
                            phase = finalPhase,
                            exitCode = result.exitCode,
                            statusMessage = result.message,
                            snackbarMessage = result.message,
                            snackbarToken = state.gameRuntime.snackbarToken + 1L
                        )
                    )
                }
            } catch (ce: CancellationException) {
                _uiState.update { state ->
                    state.copy(
                        gameRuntime = state.gameRuntime.copy(
                            phase = GameLaunchPhase.EXITED,
                            statusMessage = "游戏启动已停止"
                        )
                    )
                }
                throw ce
            } catch (t: Throwable) {
                val errMsg = t.message ?: "启动游戏发生未知异常"
                AppLogger.e("AICL_RUNTIME", "Unexpected game launch failure", t)
                appendRuntimeLog("[ERROR] $errMsg")
                _uiState.update { state ->
                    state.copy(
                        gameRuntime = state.gameRuntime.copy(
                            phase = GameLaunchPhase.FAILED,
                            statusMessage = errMsg,
                            snackbarMessage = errMsg,
                            snackbarToken = state.gameRuntime.snackbarToken + 1L
                        )
                    )
                }
            } finally {
                unityLogProbeJob?.cancel()
                _uiState.update { state ->
                    state.copy(
                        gameRuntime = state.gameRuntime.copy(isDisplayActive = false)
                    )
                }
                if (activeGameBackend === backend) {
                    activeGameBackend = null
                }
            }
        }
    }

    fun runWineProbe(mode: String = FexWineGameRuntimeBackend.WINE_PROBE_CMD) {
        val storagePaths = storagePathProviderOverride
            ?: appContext?.let { CapabilityStoragePathProvider(it) }
        val probeDir = storagePaths?.gamesDir
        launchGame(
            gameDirOverride = probeDir,
            executableOverride = null,
            envOverrides = mapOf(FexWineGameRuntimeBackend.ENV_WINE_PROBE to mode)
        )
    }

    private fun appendRuntimeLog(line: String) {
        _uiState.update { state ->
            state.copy(
                gameRuntime = state.gameRuntime.copy(
                    logs = appendBoundedLog(state.gameRuntime.logs, line)
                )
            )
        }
    }

    private fun appendBoundedLog(current: List<String>, line: String): List<String> {
        val next = ArrayList<String>(minOf(current.size + 1, MAX_RUNTIME_LOG_LINES))
        val dropCount = (current.size + 1 - MAX_RUNTIME_LOG_LINES).coerceAtLeast(0)
        for (i in dropCount until current.size) {
            next.add(current[i])
        }
        next.add(line)
        return next
    }

    private fun findCandidateExecutable(gameRootDir: File, candidates: List<String>): File? {
        for (candidate in candidates) {
            val scan = GameInstallScanner.scan(gameRootDir, LaunchTargetConfig(defaultExecutableName = candidate))
            if (scan is GameScanResult.Found && scan.executableFile.isFile) {
                return scan.executableFile
            }
        }
        return null
    }

    fun refreshEnvironmentReadiness(): EnvironmentReadinessReport? = checkAndPublishReadiness()

    fun consumeEnvironmentSnackbar() {
        _uiState.update { state ->
            state.copy(environmentProvision = state.environmentProvision.copy(snackbarMessage = null))
        }
    }

    fun dismissAutoProvisionDialog() {
        _uiState.update { state ->
            state.copy(
                environmentProvision = state.environmentProvision.copy(
                    pendingConfirmAction = null,
                    missingComponentNames = emptyList()
                )
            )
        }
    }

    fun requestEnvironmentInitialization() {
        if (_uiState.value.environmentProvision.isProvisioning) return
        val report = checkAndPublishReadiness()
        if (report != null && report.isReady) {
            _uiState.update { state ->
                state.copy(
                    environmentProvision = state.environmentProvision.copy(
                        snackbarMessage = "运行环境已就绪，无需重复下载",
                        snackbarToken = state.environmentProvision.snackbarToken + 1L
                    )
                )
            }
            return
        }
        startAutoProvision(PendingEnvironmentAction.InitOnly)
    }

    fun confirmAutoProvision() {
        val action = _uiState.value.environmentProvision.pendingConfirmAction ?: PendingEnvironmentAction.InitOnly
        _uiState.update { state ->
            state.copy(
                environmentProvision = state.environmentProvision.copy(
                    pendingConfirmAction = null,
                    missingComponentNames = emptyList()
                )
            )
        }
        startAutoProvision(action)
    }

    fun cancelAutoProvision() {
        provisionJob?.cancel()
        provisionJob = null
        val refreshed = resolveProvisioner()?.checkReadiness()
        _uiState.update { state ->
            state.copy(
                environmentProvision = state.environmentProvision.copy(
                    overallState = refreshed?.overallState ?: OverallEnvironmentState.UNINITIALIZED,
                    components = refreshed?.components ?: state.environmentProvision.components,
                    isProvisioning = false,
                    currentStageLabel = "",
                    progressPercent = 0,
                    errorMessage = null,
                    snackbarMessage = "已取消运行环境初始化",
                    snackbarToken = state.environmentProvision.snackbarToken + 1L
                )
            )
        }
    }

    fun requestResetEnvironment() {
        val env = _uiState.value.environmentProvision
        if (env.isProvisioning || env.isResetting) return
        _uiState.update { state ->
            state.copy(
                environmentProvision = state.environmentProvision.copy(
                    showResetConfirmDialog = true
                )
            )
        }
    }

    fun dismissResetEnvironmentDialog() {
        _uiState.update { state ->
            state.copy(
                environmentProvision = state.environmentProvision.copy(
                    showResetConfirmDialog = false
                )
            )
        }
    }

    fun resetEnvironment() {
        val env = _uiState.value.environmentProvision
        if (env.isResetting) return
        provisionJob?.cancel()
        provisionJob = null
        if (_uiState.value.gameRuntime.phase == GameLaunchPhase.RUNNING ||
            _uiState.value.gameRuntime.phase == GameLaunchPhase.PREPARING
        ) {
            stopGame()
        }

        val storagePaths = storagePathProviderOverride
            ?: appContext?.let { CapabilityStoragePathProvider(it) }
        if (storagePaths == null) {
            val msg = "无法重置运行环境：存储路径未初始化"
            _uiState.update { state ->
                state.copy(
                    environmentProvision = state.environmentProvision.copy(
                        showResetConfirmDialog = false,
                        isResetting = false,
                        errorMessage = msg,
                        snackbarMessage = msg,
                        snackbarToken = state.environmentProvision.snackbarToken + 1L
                    )
                )
            }
            return
        }

        _uiState.update { state ->
            state.copy(
                environmentProvision = state.environmentProvision.copy(
                    showResetConfirmDialog = false,
                    isProvisioning = false,
                    isResetting = true,
                    currentStageLabel = "正在清理运行环境目录...",
                    progressPercent = 0,
                    errorMessage = null
                )
            )
        }

        workerScope.launch {
            val result = try {
                EnvironmentManager.resetEnvironment(
                    pathProvider = storagePaths,
                    ioDispatcher = ioDispatcher
                )
            } catch (t: Throwable) {
                AppLogger.e("AICL_VM", "Unexpected error resetting runtime environment", t)
                EnvironmentResetResult(
                    success = false,
                    clearedDirectories = emptyList(),
                    failedDirectories = listOf("runtime"),
                    message = "重置运行环境异常：${t.message ?: t.javaClass.simpleName}"
                )
            }

            val resetComponents = listOf(
                ComponentReadinessSnapshot(RuntimeComponentId.AICP, ComponentReadinessState.UNINITIALIZED, "未初始化"),
                ComponentReadinessSnapshot(RuntimeComponentId.WINE, ComponentReadinessState.UNINITIALIZED, "未初始化"),
                ComponentReadinessSnapshot(RuntimeComponentId.DXVK, ComponentReadinessState.UNINITIALIZED, "未初始化")
            )
            _uiState.update { state ->
                state.copy(
                    environmentProvision = state.environmentProvision.copy(
                        overallState = OverallEnvironmentState.UNINITIALIZED,
                        components = resetComponents,
                        isProvisioning = false,
                        isResetting = false,
                        showResetConfirmDialog = false,
                        currentStageLabel = "",
                        progressPercent = 0,
                        errorMessage = if (result.success) null else result.message,
                        pendingConfirmAction = null,
                        missingComponentNames = emptyList(),
                        snackbarMessage = result.message,
                        snackbarToken = state.environmentProvision.snackbarToken + 1L
                    )
                )
            }
        }
    }

    private fun resolveProvisioner(): RuntimeAutoProvisioner? =
        runtimeProvisionerOverride
            ?: (AppCapabilities.registry.resolve(CapabilityType.RUNTIME_PROVISIONER) as? RuntimeProvisionerProvider)?.provisioner()

    private fun shouldInterceptWithReadinessCheck(hasActionOverride: Boolean): Boolean {
        if (runtimeProvisionerOverride != null) return true
        if (hasActionOverride) return false
        return resolveProvisioner() != null
    }

    private fun checkAndPublishReadiness(): EnvironmentReadinessReport? {
        val provisioner = resolveProvisioner() ?: return null
        val report = provisioner.checkReadiness()
        _uiState.update { state ->
            val keepBusy = state.environmentProvision.isProvisioning
            state.copy(
                environmentProvision = state.environmentProvision.copy(
                    overallState = if (keepBusy) OverallEnvironmentState.INITIALIZING else report.overallState,
                    components = report.components,
                    errorMessage = if (report.isReady) null else state.environmentProvision.errorMessage
                )
            )
        }
        return report
    }

    private fun promptAutoProvision(
        action: PendingEnvironmentAction,
        report: EnvironmentReadinessReport
    ) {
        _uiState.update { state ->
            state.copy(
                environmentProvision = state.environmentProvision.copy(
                    overallState = report.overallState,
                    components = report.components,
                    pendingConfirmAction = action,
                    missingComponentNames = report.missingComponents.map { it.displayName }
                )
            )
        }
    }

    private fun startAutoProvision(nextAction: PendingEnvironmentAction) {
        if (_uiState.value.environmentProvision.isProvisioning) return
        val provisioner = resolveProvisioner()
        if (provisioner == null) {
            val msg = "运行环境自动装配模块未注册"
            _uiState.update { state ->
                state.copy(
                    environmentProvision = state.environmentProvision.copy(
                        overallState = OverallEnvironmentState.FAILED,
                        isProvisioning = false,
                        errorMessage = msg,
                        snackbarMessage = msg,
                        snackbarToken = state.environmentProvision.snackbarToken + 1L
                    )
                )
            }
            return
        }

        _uiState.update { state ->
            state.copy(
                environmentProvision = state.environmentProvision.copy(
                    overallState = OverallEnvironmentState.INITIALIZING,
                    isProvisioning = true,
                    currentStageLabel = "正在检查并准备下载缺失依赖...",
                    progressPercent = 0,
                    errorMessage = null
                )
            )
        }

        provisionJob = workerScope.launch {
            try {
                val report = provisioner.provisionMissing(
                    onProgress = { progress ->
                        _uiState.update { state ->
                            val updatedComponents = state.environmentProvision.components.map { comp ->
                                if (comp.id == progress.activeComponent) {
                                    comp.copy(
                                        state = ComponentReadinessState.PROVISIONING,
                                        detail = progress.stageLabel
                                    )
                                } else {
                                    comp
                                }
                            }
                            state.copy(
                                environmentProvision = state.environmentProvision.copy(
                                    overallState = OverallEnvironmentState.INITIALIZING,
                                    components = updatedComponents,
                                    isProvisioning = true,
                                    currentStageLabel = progress.stageLabel,
                                    progressPercent = progress.overallPercent
                                )
                            )
                        }
                    }
                )
                AppCapabilities.registry.refresh()
                _uiState.update { state ->
                    val statusMsg = if (report.isReady) "运行环境已就绪" else "部分依赖仍未就绪，请重试"
                    state.copy(
                        environmentProvision = state.environmentProvision.copy(
                            overallState = report.overallState,
                            components = report.components,
                            isProvisioning = false,
                            currentStageLabel = if (report.isReady) "已就绪" else "",
                            progressPercent = if (report.isReady) 100 else 0,
                            errorMessage = if (report.isReady) null else statusMsg,
                            snackbarMessage = statusMsg,
                            snackbarToken = state.environmentProvision.snackbarToken + 1L
                        )
                    )
                }
                if (report.isReady) {
                    when (nextAction) {
                        is PendingEnvironmentAction.ApplyPatch -> applyAicpPatchInternal(
                            manifestPath = nextAction.manifestPath,
                            gameDir = nextAction.gameDir,
                            dryRun = nextAction.dryRun,
                            patchEntry = nextAction.patchEntry,
                            skipReadinessCheck = true
                        )
                        is PendingEnvironmentAction.LaunchGame -> launchGameInternal(
                            gameDirOverride = nextAction.gameDirOverride,
                            executableOverride = nextAction.executableOverride,
                            envOverrides = nextAction.envOverrides,
                            skipReadinessCheck = true
                        )
                        PendingEnvironmentAction.InitOnly -> Unit
                    }
                }
            } catch (ce: CancellationException) {
                val refreshed = provisioner.checkReadiness()
                _uiState.update { state ->
                    state.copy(
                        environmentProvision = state.environmentProvision.copy(
                            overallState = refreshed.overallState,
                            components = refreshed.components,
                            isProvisioning = false,
                            currentStageLabel = "",
                            progressPercent = 0
                        )
                    )
                }
                throw ce
            } catch (t: Throwable) {
                val errMsg = t.message ?: "运行环境自动下载/装配失败"
                AppLogger.e("AICL_PROVISION", "Runtime environment auto-provision failed", t)
                val refreshed = provisioner.checkReadiness()
                _uiState.update { state ->
                    state.copy(
                        environmentProvision = state.environmentProvision.copy(
                            overallState = OverallEnvironmentState.FAILED,
                            components = refreshed.components,
                            isProvisioning = false,
                            currentStageLabel = "",
                            progressPercent = 0,
                            errorMessage = errMsg,
                            snackbarMessage = "环境初始化失败：$errMsg",
                            snackbarToken = state.environmentProvision.snackbarToken + 1L
                        )
                    )
                }
            }
        }
    }

    private fun resolveModPatchRepository(): ModPatchRepository? =
        modPatchRepositoryOverride
            ?: appContext?.let { ModPatchRepository(CapabilityStoragePathProvider(it)) }

    private fun refreshLocalModManifests() {
        val repo = resolveModPatchRepository() ?: return
        val local = repo.scanLocalManifests()
        _uiState.update { state ->
            if (state.modRegistry.patches.isNotEmpty() && !state.modRegistry.fallbackUsed) {
                return@update state
            }
            val msg = if (local.isEmpty()) {
                ModPatchRepository.EMPTY_STATE_MESSAGE
            } else {
                "检测到本地补丁清单 (${local.size} 项)"
            }
            state.copy(
                modRegistry = state.modRegistry.copy(
                    patches = local,
                    selectedPatchId = state.modRegistry.selectedPatchId ?: local.firstOrNull()?.id,
                    statusMessage = msg
                )
            )
        }
    }

    fun openSecondaryRoute(route: SecondaryRoute) {
        _uiState.update { it.copy(secondaryRoute = route) }
        if (route == SecondaryRoute.SETTINGS) {
            refreshCacheSize()
        }
    }

    fun closeSecondaryRoute() {
        _uiState.update { it.copy(secondaryRoute = null) }
    }

    fun setThemeMode(mode: ThemeMode) {
        activeSettingsManager.setThemeMode(mode)
        _settings.value = activeSettingsManager.current
    }

    fun setLanguage(language: AppLanguage) {
        activeSettingsManager.setLanguage(language)
        _settings.value = activeSettingsManager.current
    }

    fun setRuntimeBackend(backend: RuntimeBackendPreference) {
        activeSettingsManager.setRuntimeBackend(backend)
        _settings.value = activeSettingsManager.current
        refreshEnvironmentReadiness()
        refreshVersionOverview()
    }

    fun setDeveloperOptionsEnabled(enabled: Boolean) {
        activeSettingsManager.setDeveloperOptionsEnabled(enabled)
        _settings.value = activeSettingsManager.current
    }

    fun setAutoScrollLogs(enabled: Boolean) {
        activeSettingsManager.setAutoScrollLogs(enabled)
        _settings.value = activeSettingsManager.current
    }

    fun setShowDxvkHud(enabled: Boolean) {
        activeSettingsManager.setShowDxvkHud(enabled)
        _settings.value = activeSettingsManager.current
    }

    fun setEnableAudioDriver(enabled: Boolean) {
        activeSettingsManager.setEnableAudioDriver(enabled)
        _settings.value = activeSettingsManager.current
    }

    fun setEnableNoExecHack(enabled: Boolean) {
        activeSettingsManager.setEnableNoExecHack(enabled)
        _settings.value = activeSettingsManager.current
    }

    fun putEnvVar(key: String, value: String): EnvVarValidationResult {
        val result = activeSettingsManager.putEnvVar(key, value)
        if (result is EnvVarValidationResult.Valid) {
            _settings.value = activeSettingsManager.current
        }
        return result
    }

    fun removeEnvVar(key: String): EnvVarValidationResult {
        val result = activeSettingsManager.removeEnvVar(key)
        if (result is EnvVarValidationResult.Valid) {
            _settings.value = activeSettingsManager.current
        }
        return result
    }

    fun restoreDefaultEnvVars(confirmMessage: String) {
        activeSettingsManager.restoreDefaultEnvVars()
        _settings.value = activeSettingsManager.current
        publishEnvSnackbar(confirmMessage)
    }

    fun rebuildWinePrefix() {
        val storagePaths = storagePathProviderOverride
            ?: appContext?.let { CapabilityStoragePathProvider(it) }
            ?: return
        workerScope.launch {
            val res = EnvironmentManager.resetWinePrefixOnly(storagePaths, ioDispatcher)
            publishEnvSnackbar(res.message)
        }
    }

    fun resetBionicWinePrefix() {
        if (_uiState.value.gameRuntime.phase == GameLaunchPhase.RUNNING ||
            _uiState.value.gameRuntime.phase == GameLaunchPhase.PREPARING
        ) {
            stopGame()
        }
        val storagePaths = storagePathProviderOverride
            ?: appContext?.let { CapabilityStoragePathProvider(it) }
            ?: return
        workerScope.launch {
            val res = EnvironmentManager.resetBionicWinePrefixOnly(storagePaths, ioDispatcher)
            publishEnvSnackbar(res.message)
        }
    }

    fun refreshCacheSize() {
        val storagePaths = storagePathProviderOverride
            ?: appContext?.let { CapabilityStoragePathProvider(it) }
            ?: return
        workerScope.launch {
            val bytes = EnvironmentManager.calculateCacheSizeBytes(storagePaths, ioDispatcher)
            _uiState.update { it.copy(cacheSizeBytes = bytes) }
        }
    }

    fun clearAppCache(onDoneMessage: (Long) -> String) {
        val storagePaths = storagePathProviderOverride
            ?: appContext?.let { CapabilityStoragePathProvider(it) }
            ?: return
        workerScope.launch {
            val freed = EnvironmentManager.clearCacheDir(storagePaths, ioDispatcher)
            val remaining = EnvironmentManager.calculateCacheSizeBytes(storagePaths, ioDispatcher)
            _uiState.update { it.copy(cacheSizeBytes = remaining) }
            publishEnvSnackbar(onDoneMessage(freed))
        }
    }

    fun clearOldLogs(doneMessage: String) {
        clearRuntimeLogs()
        publishEnvSnackbar(doneMessage)
    }

    fun exportLogsToFile(onResult: (Boolean, String) -> Unit) {
        val storagePaths = storagePathProviderOverride
            ?: appContext?.let { CapabilityStoragePathProvider(it) }
        if (storagePaths == null) {
            onResult(false, "Storage unavailable")
            return
        }
        val snapshot = _uiState.value.gameRuntime.logs
        workerScope.launch {
            try {
                val logDir = File(storagePaths.filesRoot, "logs").apply { mkdirs() }
                val outFile = File(logDir, "aicl_runtime_${System.currentTimeMillis()}.log")
                outFile.writeText(snapshot.joinToString("\n"), Charsets.UTF_8)
                onResult(true, outFile.absolutePath)
            } catch (t: Throwable) {
                AppLogger.e("AICL_LOG", "Failed exporting runtime logs", t)
                onResult(false, t.message ?: t.javaClass.simpleName)
            }
        }
    }

    fun refreshVersionOverview() {
        val storagePaths = storagePathProviderOverride
            ?: appContext?.let { CapabilityStoragePathProvider(it) }
        workerScope.launch {
            _uiState.update { state ->
                state.copy(
                    versionOverview = state.versionOverview.copy(
                        isChecking = true,
                        checkProgressPercent = 35
                    )
                )
            }
            val manifest = RuntimeDepsManifestRepository.load(storagePaths?.depsManifestFile)
            val detectedGameVer = try {
                storagePaths?.gamesDir?.listFiles { f -> f.isDirectory }
                    ?.firstOrNull()
                    ?.name
                    ?.substringBefore('-')
                    ?.takeIf { it.isNotBlank() }
                    ?: "未安装"
            } catch (t: Throwable) {
                AppLogger.w("AICL_VER", "Failed probing installed game version", t)
                "未安装"
            }
            val cloudAicp = manifest.aicp.version.ifBlank { "latest" }
            val localAicp = appContext?.let { ctx ->
                runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0)?.versionName }.getOrNull()
            }?.takeIf { it.isNotBlank() } ?: "0.1.3j"
            val updState = _uiState.value.aboutPage.updateState
            val hasUpdate = updState.phase == UpdateCheckPhase.UPDATE_AVAILABLE
            val cloudTag = updState.latestVersionLabel?.takeIf { it.isNotBlank() } ?: cloudAicp
            val effectiveWineVersion = when (activeSettingsManager.current.runtimeBackend) {
                RuntimeBackendPreference.BIONIC_AICR -> "${manifest.bionicWine.version} (Bionic)"
                RuntimeBackendPreference.PROOT_FEX -> "${manifest.wine.version} (PRoot)"
            }
            _uiState.update { state ->
                state.copy(
                    versionOverview = state.versionOverview.copy(
                        gameVersion = detectedGameVer,
                        wineVersion = effectiveWineVersion,
                        dxvkVersion = manifest.dxvk.version,
                        fexVersion = "ARM64EC / FEX-2611.1",
                        modFrameworkVersion = "AICP",
                        localAicpVersion = localAicp,
                        cloudAicpVersion = cloudTag,
                        hasAicpUpdate = hasUpdate,
                        isChecking = false,
                        checkProgressPercent = 100
                    )
                )
            }
        }
    }

    private fun publishEnvSnackbar(message: String) {
        _uiState.update { state ->
            state.copy(
                environmentProvision = state.environmentProvision.copy(
                    snackbarMessage = message,
                    snackbarToken = state.environmentProvision.snackbarToken + 1L
                )
            )
        }
    }

    companion object {
        private const val MAX_RUNTIME_LOG_LINES = 3000

        internal fun sanitizeDownloadFileName(raw: String, fallback: String): String {
            val base = raw.replace('\\', '/')
                .substringAfterLast('/')
                .trim()
                .replace("..", "_")
                .replace(Regex("[\\u0000-\\u001F]"), "")
            val safeFallback = fallback.replace('\\', '/').substringAfterLast('/').ifBlank { "download.bin" }
            if (base.isBlank() || base == "." || base == "..") {
                return safeFallback
            }
            return base
        }
    }
}
