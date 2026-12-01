package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.AicpAssetDeployer
import com.aliceincradle.launcher.capability.AicpBuildMode
import com.aliceincradle.launcher.capability.AicpDeployStatus
import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.RuntimeDepsManifest
import com.aliceincradle.launcher.capability.RuntimeDepsManifestRepository
import com.aliceincradle.launcher.capability.RuntimeProvisionerProvider
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class RuntimeComponentId(val displayName: String) {
    AICP("AICP 补丁引擎"),
    WINE("Wine 运行时"),
    DXVK("DXVK 图形库")
}

enum class ComponentReadinessState(val label: String) {
    UNINITIALIZED("未初始化"),
    PROVISIONING("初始化中"),
    READY("已就绪"),
    FAILED("失败可重试")
}

enum class OverallEnvironmentState(val label: String) {
    UNINITIALIZED("未初始化"),
    INITIALIZING("初始化中"),
    READY("已就绪"),
    FAILED("失败可重试")
}

data class ComponentReadinessSnapshot(
    val id: RuntimeComponentId,
    val state: ComponentReadinessState,
    val detail: String = ""
)

data class EnvironmentReadinessReport(
    val overallState: OverallEnvironmentState,
    val components: List<ComponentReadinessSnapshot>,
    val missingComponents: List<RuntimeComponentId>
) {
    val isReady: Boolean get() = missingComponents.isEmpty()

    fun isReadyFor(required: Set<RuntimeComponentId>): Boolean =
        required.none { it in missingComponents }

    fun missingFor(required: Set<RuntimeComponentId>): List<RuntimeComponentId> =
        missingComponents.filter { it in required }
}

data class ProvisionProgressUpdate(
    val activeComponent: RuntimeComponentId,
    val stageLabel: String,
    val componentPercent: Int,
    val overallPercent: Int,
    val detail: String = ""
)

/**
 * Dynamically checks AICP, Wine, and DXVK availability without ever locking the app into
 * a dead error state at startup (missing assets map to `UNINITIALIZED` so users can auto-provision).
 */
object EnvironmentReadinessChecker {
    fun check(
        pathProvider: StoragePathProvider,
        buildMode: AicpBuildMode,
        manifest: RuntimeDepsManifest = RuntimeDepsManifestRepository.load(pathProvider.depsManifestFile)
    ): EnvironmentReadinessReport {
        val aicpProbe = AicpAssetDeployer.probeAicpStatus(pathProvider, buildMode)
        val aicpSnapshot = when (aicpProbe.status) {
            AicpDeployStatus.READY_NATIVE,
            AicpDeployStatus.READY_FILES -> ComponentReadinessSnapshot(
                id = RuntimeComponentId.AICP,
                state = ComponentReadinessState.READY,
                detail = aicpProbe.message
            )
            AicpDeployStatus.NOEXEC_BLOCKED -> ComponentReadinessSnapshot(
                id = RuntimeComponentId.AICP,
                state = ComponentReadinessState.FAILED,
                detail = aicpProbe.message
            )
            AicpDeployStatus.UNINITIALIZED -> ComponentReadinessSnapshot(
                id = RuntimeComponentId.AICP,
                state = ComponentReadinessState.UNINITIALIZED,
                detail = aicpProbe.message
            )
        }

        val wineReady = WineRuntimeExtractor.isRuntimeExtractedReady(
            wineRuntimeDir = pathProvider.wineRuntimeDir,
            nativeLibraryDir = pathProvider.nativeLibraryDir
        )
        val cachedWineArchive = WineRuntimeExtractor.findWineArchive(pathProvider.depsWineDir)
        val wineSnapshot = when {
            wineReady -> ComponentReadinessSnapshot(
                id = RuntimeComponentId.WINE,
                state = ComponentReadinessState.READY,
                detail = "已就绪 (${pathProvider.wineRuntimeDir.name})"
            )
            cachedWineArchive != null -> ComponentReadinessSnapshot(
                id = RuntimeComponentId.WINE,
                state = ComponentReadinessState.UNINITIALIZED,
                detail = "已缓存 ${cachedWineArchive.name}，待解包"
            )
            else -> ComponentReadinessSnapshot(
                id = RuntimeComponentId.WINE,
                state = ComponentReadinessState.UNINITIALIZED,
                detail = "未初始化 (${manifest.wine.version})"
            )
        }

        val dxvkAllowList = manifest.dxvk.extractAllowList.ifEmpty { FexWineRuntimeConfig.DEFAULT_DXVK_DLLS }
        val dxvkReady = DxvkMounter.hasRequiredDlls(pathProvider.depsDxvkDir, dxvkAllowList)
        val dxvkSnapshot = if (dxvkReady) {
            ComponentReadinessSnapshot(
                id = RuntimeComponentId.DXVK,
                state = ComponentReadinessState.READY,
                detail = "已就绪 (${dxvkAllowList.joinToString(", ")})"
            )
        } else {
            ComponentReadinessSnapshot(
                id = RuntimeComponentId.DXVK,
                state = ComponentReadinessState.UNINITIALIZED,
                detail = "未初始化 (${manifest.dxvk.version})"
            )
        }

        val snapshots = listOf(aicpSnapshot, wineSnapshot, dxvkSnapshot)
        val missing = snapshots
            .filter { it.state != ComponentReadinessState.READY }
            .map { it.id }

        val overall = when {
            missing.isEmpty() -> OverallEnvironmentState.READY
            else -> OverallEnvironmentState.UNINITIALIZED
        }

        return EnvironmentReadinessReport(
            overallState = overall,
            components = snapshots,
            missingComponents = missing
        )
    }
}

/**
 * Serialized, cancellable auto-provisioner downloading & unpacking missing AICP, Wine, and DXVK
 * dependencies strictly inside app-private `filesDir` / `cacheDir` with Mutex re-entrancy protection.
 */
class RuntimeAutoProvisioner(
    private val pathProvider: StoragePathProvider,
    private val buildMode: AicpBuildMode,
    private val manifestProvider: () -> RuntimeDepsManifest = {
        RuntimeDepsManifestRepository.load(pathProvider.depsManifestFile)
    },
    private val downloader: RuntimeAssetDownloader = RuntimeAssetDownloader(),
    private val onProvisionCompleted: () -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val provisionMutex = Mutex()

    fun checkReadiness(): EnvironmentReadinessReport =
        EnvironmentReadinessChecker.check(
            pathProvider = pathProvider,
            buildMode = buildMode,
            manifest = manifestProvider()
        )

    suspend fun provisionMissing(
        targetComponents: List<RuntimeComponentId> = RuntimeComponentId.entries,
        onProgress: (ProvisionProgressUpdate) -> Unit = {}
    ): EnvironmentReadinessReport = withContext(ioDispatcher) {
        provisionMutex.withLock {
            val manifest = manifestProvider()
            val initialReport = EnvironmentReadinessChecker.check(pathProvider, buildMode, manifest)
            val missingQueue = targetComponents.filter { it in initialReport.missingComponents }
            if (missingQueue.isEmpty()) {
                return@withLock initialReport
            }

            val totalSteps = missingQueue.size
            missingQueue.forEachIndexed { idx, component ->
                coroutineContext.ensureActive()
                val stepBase = (idx * 100) / totalSteps
                val stepSpan = 100 / totalSteps
                try {
                    when (component) {
                        RuntimeComponentId.AICP -> provisionAicp(manifest, stepBase, stepSpan, onProgress)
                        RuntimeComponentId.WINE -> provisionWine(manifest, stepBase, stepSpan, onProgress)
                        RuntimeComponentId.DXVK -> provisionDxvk(manifest, stepBase, stepSpan, onProgress)
                    }
                } catch (ce: CancellationException) {
                    AppLogger.w(TAG, "Auto-provisioning cancelled during ${component.name}")
                    throw ce
                }
            }

            onProvisionCompleted()
            EnvironmentReadinessChecker.check(pathProvider, buildMode, manifest)
        }
    }

    private suspend fun provisionAicp(
        manifest: RuntimeDepsManifest,
        stepBase: Int,
        stepSpan: Int,
        onProgress: (ProvisionProgressUpdate) -> Unit
    ) {
        onProgress(
            ProvisionProgressUpdate(
                activeComponent = RuntimeComponentId.AICP,
                stageLabel = "正在部署 AICP 补丁引擎...",
                componentPercent = 0,
                overallPercent = stepBase
            )
        )
        AicpAssetDeployer.provisionAicpBinary(
            pathProvider = pathProvider,
            spec = manifest.aicp,
            buildMode = buildMode,
            downloader = downloader,
            onProgress = { dl ->
                val overall = (stepBase + (dl.percent * stepSpan) / 100).coerceIn(0, 100)
                onProgress(
                    ProvisionProgressUpdate(
                        activeComponent = RuntimeComponentId.AICP,
                        stageLabel = "正在下载 AICP 补丁引擎 (${dl.percent}%)",
                        componentPercent = dl.percent,
                        overallPercent = overall,
                        detail = dl.activeUrl
                    )
                )
            }
        )
    }

    private suspend fun provisionWine(
        manifest: RuntimeDepsManifest,
        stepBase: Int,
        stepSpan: Int,
        onProgress: (ProvisionProgressUpdate) -> Unit
    ) {
        val localArchive = WineRuntimeExtractor.findWineArchive(pathProvider.depsWineDir)
        if (localArchive != null) {
            onProgress(
                ProvisionProgressUpdate(
                    activeComponent = RuntimeComponentId.WINE,
                    stageLabel = "正在解包本地 Wine 运行时...",
                    componentPercent = 50,
                    overallPercent = (stepBase + stepSpan / 2).coerceIn(0, 100),
                    detail = localArchive.name
                )
            )
            WineRuntimeExtractor.installArchive(
                archive = localArchive,
                wineRuntimeDir = pathProvider.wineRuntimeDir,
                extraDllSearchDir = pathProvider.depsWineDir
            )
            onProgress(
                ProvisionProgressUpdate(
                    activeComponent = RuntimeComponentId.WINE,
                    stageLabel = "Wine 运行时解包完成",
                    componentPercent = 100,
                    overallPercent = (stepBase + stepSpan).coerceIn(0, 100)
                )
            )
            return
        }

        val cachedArchive = File(pathProvider.depsCacheDir, manifest.wine.archiveName)
        try {
            downloader.download(
                spec = manifest.wine,
                targetFile = cachedArchive,
                onProgress = { dl ->
                    // Allocate 80% of this step to download, 20% to tar.gz extraction.
                    val compPct = (dl.percent * 80) / 100
                    val overall = (stepBase + (compPct * stepSpan) / 100).coerceIn(0, 100)
                    onProgress(
                        ProvisionProgressUpdate(
                            activeComponent = RuntimeComponentId.WINE,
                            stageLabel = "正在下载 Wine 运行时 (${dl.percent}%)",
                            componentPercent = compPct,
                            overallPercent = overall,
                            detail = dl.activeUrl
                        )
                    )
                }
            )
            coroutineContext.ensureActive()
            onProgress(
                ProvisionProgressUpdate(
                    activeComponent = RuntimeComponentId.WINE,
                    stageLabel = "正在流式解包 Wine 运行时至私有目录...",
                    componentPercent = 85,
                    overallPercent = (stepBase + (85 * stepSpan) / 100).coerceIn(0, 100),
                    detail = cachedArchive.name
                )
            )
            WineRuntimeExtractor.installArchive(
                archive = cachedArchive,
                wineRuntimeDir = pathProvider.wineRuntimeDir,
                extraDllSearchDir = pathProvider.depsWineDir
            )
            onProgress(
                ProvisionProgressUpdate(
                    activeComponent = RuntimeComponentId.WINE,
                    stageLabel = "Wine 运行时就绪",
                    componentPercent = 100,
                    overallPercent = (stepBase + stepSpan).coerceIn(0, 100)
                )
            )
        } finally {
            if (cachedArchive.exists()) {
                cachedArchive.delete()
            }
        }
    }

    private suspend fun provisionDxvk(
        manifest: RuntimeDepsManifest,
        stepBase: Int,
        stepSpan: Int,
        onProgress: (ProvisionProgressUpdate) -> Unit
    ) {
        val cachedArchive = File(pathProvider.depsCacheDir, manifest.dxvk.archiveName)
        val allowList = manifest.dxvk.extractAllowList.ifEmpty { FexWineRuntimeConfig.DEFAULT_DXVK_DLLS }
        try {
            downloader.download(
                spec = manifest.dxvk,
                targetFile = cachedArchive,
                onProgress = { dl ->
                    val compPct = (dl.percent * 80) / 100
                    val overall = (stepBase + (compPct * stepSpan) / 100).coerceIn(0, 100)
                    onProgress(
                        ProvisionProgressUpdate(
                            activeComponent = RuntimeComponentId.DXVK,
                            stageLabel = "正在下载 DXVK 图形库 (${dl.percent}%)",
                            componentPercent = compPct,
                            overallPercent = overall,
                            detail = dl.activeUrl
                        )
                    )
                }
            )
            coroutineContext.ensureActive()
            onProgress(
                ProvisionProgressUpdate(
                    activeComponent = RuntimeComponentId.DXVK,
                    stageLabel = "正在提取 DXVK 核心 DLL (${allowList.joinToString(", ")})...",
                    componentPercent = 90,
                    overallPercent = (stepBase + (90 * stepSpan) / 100).coerceIn(0, 100),
                    detail = cachedArchive.name
                )
            )
            DxvkMounter.extractDllsFromArchive(
                archive = cachedArchive,
                destDxvkDir = pathProvider.depsDxvkDir,
                allowList = allowList,
                versionLabel = manifest.dxvk.version
            )
            onProgress(
                ProvisionProgressUpdate(
                    activeComponent = RuntimeComponentId.DXVK,
                    stageLabel = "DXVK 图形库就绪",
                    componentPercent = 100,
                    overallPercent = (stepBase + stepSpan).coerceIn(0, 100)
                )
            )
        } finally {
            if (cachedArchive.exists()) {
                cachedArchive.delete()
            }
        }
    }

    companion object {
        private const val TAG = "AICL_PROVISIONER"
    }
}

/**
 * CapabilityRegistry module exposing [RuntimeAutoProvisioner] parameterized by build edition.
 */
class RuntimeProvisionerModule(
    private val pathProvider: StoragePathProvider,
    override val buildMode: AicpBuildMode,
    private val onProvisionCompleted: () -> Unit = {},
    override val priority: Int = 20
) : RuntimeProvisionerProvider {
    override val id: String = ID
    override val displayName: String = "运行环境自动装配器"
    override val description: String = "动态检测 AICP / Wine / DXVK 依赖就绪度并按需流式下载解包"
    override val capabilityType: String = CapabilityType.RUNTIME_PROVISIONER

    private val instance: RuntimeAutoProvisioner by lazy {
        RuntimeAutoProvisioner(
            pathProvider = pathProvider,
            buildMode = buildMode,
            onProvisionCompleted = onProvisionCompleted
        )
    }

    override fun isAvailable(): Boolean = true
    override fun register() = Unit
    override fun unregister() = Unit
    override fun provisioner(): RuntimeAutoProvisioner = instance

    companion object {
        const val ID = "runtime.auto_provisioner"
    }
}
