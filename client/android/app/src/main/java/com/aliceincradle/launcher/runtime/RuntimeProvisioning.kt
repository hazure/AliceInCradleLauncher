package com.aliceincradle.launcher.runtime

import android.os.StatFs
import com.aliceincradle.launcher.capability.AicpAssetDeployer
import com.aliceincradle.launcher.capability.AicpBuildMode
import com.aliceincradle.launcher.capability.AicpDeployStatus
import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.RuntimeDepsManifest
import com.aliceincradle.launcher.capability.RuntimeDepsManifestRepository
import com.aliceincradle.launcher.capability.RuntimeProvisionerProvider
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.data.RuntimeBackendPreference
import com.aliceincradle.launcher.data.SettingsManager
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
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
    DXVK("DXVK 图形库"),
    BIONIC_WINE("Bionic Wine 运行时"),
    FEX_DLLS("FEX ARM64EC 转译模块"),
    DAC_LAYER("DAC 图形层")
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
    fun requiredComponentsFor(backendPreference: RuntimeBackendPreference): List<RuntimeComponentId> =
        when (backendPreference) {
            RuntimeBackendPreference.BIONIC_AICR -> listOf(
                RuntimeComponentId.AICP,
                RuntimeComponentId.BIONIC_WINE,
                RuntimeComponentId.FEX_DLLS,
                RuntimeComponentId.DAC_LAYER,
                RuntimeComponentId.DXVK
            )
            RuntimeBackendPreference.PROOT_FEX -> listOf(
                RuntimeComponentId.AICP,
                RuntimeComponentId.WINE,
                RuntimeComponentId.DXVK
            )
        }

    fun isFexDllsReady(pathProvider: StoragePathProvider, expectedVersion: String? = null): Boolean {
        val dir = pathProvider.depsFexDir
        if (!dir.isDirectory) return false
        val hasArm64Ec = File(dir, "libarm64ecfex.dll").isFile
        val hasWow64 = File(dir, "libwow64fex.dll").isFile
        return hasArm64Ec && hasWow64 && RuntimeAutoProvisioner.isReadyMarkerValid(dir, expectedVersion)
    }

    fun isBionicWineReady(pathProvider: StoragePathProvider, expectedVersion: String? = null): Boolean {
        val dir = pathProvider.bionicWineDir
        return File(dir, "bin/wine").isFile &&
            File(dir, "bin/wineserver").isFile &&
            RuntimeAutoProvisioner.isReadyMarkerValid(dir, expectedVersion)
    }

    fun isDacLayerReady(pathProvider: StoragePathProvider, expectedVersion: String? = null): Boolean {
        val dir = pathProvider.dacLayerDir
        return pathProvider.dacLayerLibraryFile.isFile &&
            pathProvider.dacLayerManifestFile.isFile &&
            RuntimeAutoProvisioner.isReadyMarkerValid(dir, expectedVersion)
    }

    fun check(
        pathProvider: StoragePathProvider,
        buildMode: AicpBuildMode,
        manifest: RuntimeDepsManifest = RuntimeDepsManifestRepository.load(pathProvider.depsManifestFile),
        backendPreference: RuntimeBackendPreference = RuntimeBackendPreference.PROOT_FEX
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

        val snapshots = when (backendPreference) {
            RuntimeBackendPreference.BIONIC_AICR -> {
                val bionicReady = isBionicWineReady(pathProvider, manifest.bionicWine.version)
                val bionicSnapshot = if (bionicReady) {
                    ComponentReadinessSnapshot(
                        id = RuntimeComponentId.BIONIC_WINE,
                        state = ComponentReadinessState.READY,
                        detail = "已就绪 (${manifest.bionicWine.version})"
                    )
                } else {
                    ComponentReadinessSnapshot(
                        id = RuntimeComponentId.BIONIC_WINE,
                        state = ComponentReadinessState.UNINITIALIZED,
                        detail = "未初始化 (${manifest.bionicWine.version})"
                    )
                }
                val fexReady = isFexDllsReady(pathProvider, manifest.fexDlls.version)
                val fexSnapshot = if (fexReady) {
                    ComponentReadinessSnapshot(
                        id = RuntimeComponentId.FEX_DLLS,
                        state = ComponentReadinessState.READY,
                        detail = "已就绪 (${manifest.fexDlls.version})"
                    )
                } else {
                    ComponentReadinessSnapshot(
                        id = RuntimeComponentId.FEX_DLLS,
                        state = ComponentReadinessState.UNINITIALIZED,
                        detail = "未初始化 (${manifest.fexDlls.version})"
                    )
                }
                val dacReady = isDacLayerReady(pathProvider, manifest.dacLayer.version)
                val dacSnapshot = if (dacReady) {
                    ComponentReadinessSnapshot(
                        id = RuntimeComponentId.DAC_LAYER,
                        state = ComponentReadinessState.READY,
                        detail = "已就绪 (${manifest.dacLayer.version})"
                    )
                } else {
                    ComponentReadinessSnapshot(
                        id = RuntimeComponentId.DAC_LAYER,
                        state = ComponentReadinessState.UNINITIALIZED,
                        detail = "未初始化 (${manifest.dacLayer.version})"
                    )
                }
                listOf(aicpSnapshot, bionicSnapshot, fexSnapshot, dacSnapshot, dxvkSnapshot)
            }
            RuntimeBackendPreference.PROOT_FEX -> listOf(aicpSnapshot, wineSnapshot, dxvkSnapshot)
        }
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
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val backendPreferenceProvider: () -> RuntimeBackendPreference = {
        RuntimeBackendPreference.PROOT_FEX
    }
) {
    private val provisionMutex = Mutex()

    fun checkReadiness(): EnvironmentReadinessReport =
        EnvironmentReadinessChecker.check(
            pathProvider = pathProvider,
            buildMode = buildMode,
            manifest = manifestProvider(),
            backendPreference = backendPreferenceProvider()
        )

    suspend fun provisionMissing(
        targetComponents: List<RuntimeComponentId>? = null,
        onProgress: (ProvisionProgressUpdate) -> Unit = {}
    ): EnvironmentReadinessReport = withContext(ioDispatcher) {
        provisionMutex.withLock {
            val manifest = manifestProvider()
            val backendPref = backendPreferenceProvider()
            val initialReport = EnvironmentReadinessChecker.check(
                pathProvider = pathProvider,
                buildMode = buildMode,
                manifest = manifest,
                backendPreference = backendPref
            )
            val effectiveTargets = targetComponents ?: EnvironmentReadinessChecker.requiredComponentsFor(backendPref)
            val missingQueue = effectiveTargets.filter { it in initialReport.missingComponents }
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
                        RuntimeComponentId.BIONIC_WINE -> provisionBionicWine(manifest, stepBase, stepSpan, onProgress)
                        RuntimeComponentId.FEX_DLLS -> provisionFexDlls(manifest, stepBase, stepSpan, onProgress)
                        RuntimeComponentId.DAC_LAYER -> provisionDacLayer(manifest, stepBase, stepSpan, onProgress)
                    }
                } catch (ce: CancellationException) {
                    AppLogger.w(TAG, "Auto-provisioning cancelled during ${component.name}")
                    throw ce
                }
            }

            onProvisionCompleted()
            EnvironmentReadinessChecker.check(
                pathProvider = pathProvider,
                buildMode = buildMode,
                manifest = manifest,
                backendPreference = backendPref
            )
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

    private suspend fun provisionBionicWine(
        manifest: RuntimeDepsManifest,
        stepBase: Int,
        stepSpan: Int,
        onProgress: (ProvisionProgressUpdate) -> Unit
    ) {
        val spec = manifest.bionicWine
        val cachedArchive = File(pathProvider.depsCacheDir, spec.archiveName)
        val stagingDir = File(pathProvider.depsCacheDir, "bionic_wine_stage_${System.currentTimeMillis()}")
        try {
            if (spec.sizeBytes > 0L) {
                requireAvailableSpace(pathProvider.depsDir, spec.sizeBytes)
            }
            downloader.download(
                spec = spec,
                targetFile = cachedArchive,
                onProgress = { dl ->
                    val compPct = (dl.percent * 75) / 100
                    val overall = (stepBase + (compPct * stepSpan) / 100).coerceIn(0, 100)
                    onProgress(
                        ProvisionProgressUpdate(
                            activeComponent = RuntimeComponentId.BIONIC_WINE,
                            stageLabel = "正在下载 Bionic Wine (${dl.percent}%)",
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
                    activeComponent = RuntimeComponentId.BIONIC_WINE,
                    stageLabel = "正在解包 Bionic Wine 至私有目录...",
                    componentPercent = 85,
                    overallPercent = (stepBase + (85 * stepSpan) / 100).coerceIn(0, 100),
                    detail = cachedArchive.name
                )
            )
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()
            WineRuntimeExtractor.extractTarOrTarGz(cachedArchive, stagingDir)
            WineRuntimeExtractor.stripSingleTopLevelDirIfPresent(stagingDir)
            if (!File(stagingDir, "bin/wine").exists() || !File(stagingDir, "bin/wineserver").exists()) {
                throw IOException("Bionic Wine 归档缺少 bin/wine 或 bin/wineserver: ${spec.archiveName}")
            }
            replaceDirectoryAtomically(stagingDir, pathProvider.bionicWineDir)
            finalizeOverlayProvisioning(
                targetDir = pathProvider.bionicWineDir,
                component = "bionic_wine",
                version = spec.version
            )
            onProgress(
                ProvisionProgressUpdate(
                    activeComponent = RuntimeComponentId.BIONIC_WINE,
                    stageLabel = "Bionic Wine 运行时就绪",
                    componentPercent = 100,
                    overallPercent = (stepBase + stepSpan).coerceIn(0, 100)
                )
            )
        } finally {
            if (cachedArchive.exists()) cachedArchive.delete()
            if (stagingDir.exists()) stagingDir.deleteRecursively()
        }
    }

    private suspend fun provisionFexDlls(
        manifest: RuntimeDepsManifest,
        stepBase: Int,
        stepSpan: Int,
        onProgress: (ProvisionProgressUpdate) -> Unit
    ) {
        val spec = manifest.fexDlls
        val cachedArchive = File(pathProvider.depsCacheDir, spec.archiveName)
        val rawExtractDir = File(pathProvider.depsCacheDir, "fex_dlls_raw_${System.currentTimeMillis()}")
        val stagingDir = File(pathProvider.depsCacheDir, "fex_dlls_stage_${System.currentTimeMillis()}")
        val requiredDlls = spec.extractAllowList.ifEmpty { listOf("libarm64ecfex.dll", "libwow64fex.dll") }
        try {
            if (spec.sizeBytes > 0L) {
                requireAvailableSpace(pathProvider.depsDir, spec.sizeBytes)
            }
            downloader.download(
                spec = spec,
                targetFile = cachedArchive,
                onProgress = { dl ->
                    val compPct = (dl.percent * 80) / 100
                    val overall = (stepBase + (compPct * stepSpan) / 100).coerceIn(0, 100)
                    onProgress(
                        ProvisionProgressUpdate(
                            activeComponent = RuntimeComponentId.FEX_DLLS,
                            stageLabel = "正在下载 FEX ARM64EC 转译模块 (${dl.percent}%)",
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
                    activeComponent = RuntimeComponentId.FEX_DLLS,
                    stageLabel = "正在提取 FEX ARM64EC/WoW64 DLL...",
                    componentPercent = 90,
                    overallPercent = (stepBase + (90 * stepSpan) / 100).coerceIn(0, 100),
                    detail = cachedArchive.name
                )
            )
            if (rawExtractDir.exists()) rawExtractDir.deleteRecursively()
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            rawExtractDir.mkdirs()
            stagingDir.mkdirs()

            WineRuntimeExtractor.extractTarOrTarGz(cachedArchive, rawExtractDir)

            val wantedLower = requiredDlls.associateBy { it.lowercase() }
            val copied = mutableSetOf<String>()
            rawExtractDir.walkTopDown().forEach { candidate ->
                if (!candidate.isFile) return@forEach
                val canonical = wantedLower[candidate.name.lowercase()] ?: return@forEach
                if (canonical !in copied) {
                    candidate.copyTo(File(stagingDir, canonical), overwrite = true)
                    copied += canonical
                }
            }
            val missing = requiredDlls.filterNot { it in copied }
            if (missing.isNotEmpty()) {
                throw IOException("FEX 转译模块归档缺少必需 DLL (${missing.joinToString(", ")}): ${spec.archiveName}")
            }

            replaceDirectoryAtomically(stagingDir, pathProvider.depsFexDir)
            finalizeOverlayProvisioning(
                targetDir = pathProvider.depsFexDir,
                component = "wine-fex-dlls",
                version = spec.version
            )
            onProgress(
                ProvisionProgressUpdate(
                    activeComponent = RuntimeComponentId.FEX_DLLS,
                    stageLabel = "FEX ARM64EC 转译模块就绪",
                    componentPercent = 100,
                    overallPercent = (stepBase + stepSpan).coerceIn(0, 100)
                )
            )
        } finally {
            if (cachedArchive.exists()) cachedArchive.delete()
            if (rawExtractDir.exists()) rawExtractDir.deleteRecursively()
            if (stagingDir.exists()) stagingDir.deleteRecursively()
        }
    }

    private suspend fun provisionDacLayer(
        manifest: RuntimeDepsManifest,
        stepBase: Int,
        stepSpan: Int,
        onProgress: (ProvisionProgressUpdate) -> Unit
    ) {
        val spec = manifest.dacLayer
        val cachedArchive = File(pathProvider.depsCacheDir, spec.archiveName)
        val stagingDir = File(pathProvider.depsCacheDir, "dac_layer_stage_${System.currentTimeMillis()}")
        try {
            downloader.download(
                spec = spec,
                targetFile = cachedArchive,
                onProgress = { dl ->
                    val compPct = (dl.percent * 80) / 100
                    val overall = (stepBase + (compPct * stepSpan) / 100).coerceIn(0, 100)
                    onProgress(
                        ProvisionProgressUpdate(
                            activeComponent = RuntimeComponentId.DAC_LAYER,
                            stageLabel = "正在下载 DAC 图形层 (${dl.percent}%)",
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
                    activeComponent = RuntimeComponentId.DAC_LAYER,
                    stageLabel = "正在解包 DAC Vulkan Layer...",
                    componentPercent = 90,
                    overallPercent = (stepBase + (90 * stepSpan) / 100).coerceIn(0, 100),
                    detail = cachedArchive.name
                )
            )
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()
            WineRuntimeExtractor.extractTarOrTarGz(cachedArchive, stagingDir)
            WineRuntimeExtractor.stripSingleTopLevelDirIfPresent(stagingDir)
            if (!File(stagingDir, StoragePathProvider.DAC_LAYER_LIB_NAME).isFile ||
                !File(stagingDir, StoragePathProvider.DAC_LAYER_MANIFEST_NAME).isFile
            ) {
                throw IOException("DAC 图形层归档缺少 libaicl_dac.so 或 VkLayer_aicl_dac.json: ${spec.archiveName}")
            }
            replaceDirectoryAtomically(stagingDir, pathProvider.dacLayerDir)
            finalizeOverlayProvisioning(
                targetDir = pathProvider.dacLayerDir,
                component = "dac_layer",
                version = spec.version
            )
            onProgress(
                ProvisionProgressUpdate(
                    activeComponent = RuntimeComponentId.DAC_LAYER,
                    stageLabel = "DAC 图形层就绪",
                    componentPercent = 100,
                    overallPercent = (stepBase + stepSpan).coerceIn(0, 100)
                )
            )
        } finally {
            if (cachedArchive.exists()) cachedArchive.delete()
            if (stagingDir.exists()) stagingDir.deleteRecursively()
        }
    }

    private fun replaceDirectoryAtomically(stagingDir: File, targetDir: File) {
        targetDir.parentFile?.mkdirs()
        val backupDir = File(targetDir.parentFile, "${targetDir.name}.bak_${System.currentTimeMillis()}")
        var backedUp = false
        try {
            if (targetDir.exists()) {
                if (targetDir.renameTo(backupDir)) {
                    backedUp = true
                } else {
                    targetDir.deleteRecursively()
                }
            }
            if (!stagingDir.renameTo(targetDir)) {
                stagingDir.copyRecursively(targetDir, overwrite = true)
            }
            if (backedUp && backupDir.exists()) {
                backupDir.deleteRecursively()
            }
        } catch (t: Throwable) {
            if (backedUp && backupDir.exists()) {
                if (targetDir.exists()) targetDir.deleteRecursively()
                backupDir.renameTo(targetDir)
            }
            throw t
        }
    }

    companion object {
        private const val TAG = "AICL_PROVISIONER"
        const val READY_MARKER_NAME = ".ready"
        const val DEFAULT_MIN_FREE_BYTES = 256L * 1024L * 1024L

        fun queryAvailableSpaceBytes(targetDir: File): Long {
            val probeDir = generateSequence(targetDir) { it.parentFile }.firstOrNull { it.exists() } ?: targetDir
            val statFsBytes = runCatching { StatFs(probeDir.absolutePath).availableBytes }.getOrNull()
            if (statFsBytes != null && statFsBytes > 0L) {
                return statFsBytes
            }
            return probeDir.usableSpace
        }

        /**
         * Pre-flight free-space guard before downloading/extracting large runtime archives
         * (`bionic_wine`, `dac_layer`, `wine`, `dxvk`).
         */
        @Throws(IOException::class)
        fun requireAvailableSpace(
            targetDir: File,
            requiredBytes: Long,
            spaceProvider: (File) -> Long = ::queryAvailableSpaceBytes
        ) {
            if (requiredBytes <= 0L) return
            val available = spaceProvider(targetDir)
            if (available < requiredBytes) {
                throw IOException(
                    "存储空间不足: 需要 ${requiredBytes / (1024L * 1024L)} MB，可用 ${available / (1024L * 1024L)} MB (${targetDir.absolutePath})"
                )
            }
        }

        /**
         * Ensures `0755` (`rwxr-xr-x`) permissions on `bin/` executables and `.so` libraries
         * inside provisioned runtime overlays (`bionic_wine`, `dac_layer`).
         */
        fun ensureRuntimeExecutablePermissions(rootDir: File): Int {
            if (!rootDir.isDirectory) return 0
            var updated = 0
            rootDir.walkTopDown().forEach { file ->
                if (!file.isFile) return@forEach
                val inBinDir = file.parentFile?.name.equals("bin", ignoreCase = true)
                val isSharedLib = file.name.endsWith(".so", ignoreCase = true) ||
                    file.name.contains(".so.", ignoreCase = true)
                if (inBinDir || isSharedLib) {
                    val okR = file.setReadable(true, false)
                    val okW = file.setWritable(true, true)
                    val okX = file.setExecutable(true, false)
                    if (okR && okW && okX) {
                        updated++
                    }
                }
            }
            return updated
        }

        /**
         * Writes `.ready.tmp` and atomically replaces `.ready` so partial extractions never appear ready.
         */
        @Throws(IOException::class)
        fun writeAtomicReadyMarker(
            targetDir: File,
            version: String,
            component: String
        ): File {
            if (!targetDir.exists() && !targetDir.mkdirs()) {
                throw IOException("无法创建就绪标记目录: ${targetDir.absolutePath}")
            }
            val tmpFile = File(targetDir, "$READY_MARKER_NAME.tmp")
            val finalFile = File(targetDir, READY_MARKER_NAME)
            val content = buildString {
                append("component=").append(component.trim()).append('\n')
                append("version=").append(version.trim()).append('\n')
                append("readyAtMs=").append(System.currentTimeMillis()).append('\n')
            }
            tmpFile.writeText(content, StandardCharsets.UTF_8)
            try {
                Files.move(
                    tmpFile.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Throwable) {
                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.delete()
                    throw IOException("原子写入就绪标记失败: ${finalFile.absolutePath}")
                }
            }
            return finalFile
        }

        fun readReadyMarkerVersion(targetDir: File): String? {
            val marker = File(targetDir, READY_MARKER_NAME)
            if (!marker.isFile) return null
            val props = Properties()
            return try {
                marker.inputStream().use { props.load(it) }
                props.getProperty("version")?.trim()?.takeIf { it.isNotEmpty() }
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Failed reading ready marker ${marker.absolutePath}", t)
                null
            }
        }

        fun isReadyMarkerValid(targetDir: File, expectedVersion: String? = null): Boolean {
            val version = readReadyMarkerVersion(targetDir) ?: return false
            return expectedVersion.isNullOrBlank() || version == expectedVersion.trim()
        }

        /**
         * Finalizes a staged `bionic_wine` or `dac_layer` directory: checks free space,
         * enforces `0755` permissions on binaries and `.so` libraries, and writes an atomic `.ready` marker.
         */
        @Throws(IOException::class)
        fun finalizeOverlayProvisioning(
            targetDir: File,
            component: String,
            version: String,
            requiredFreeBytes: Long = 0L,
            spaceProvider: (File) -> Long = ::queryAvailableSpaceBytes
        ): File {
            if (requiredFreeBytes > 0L) {
                requireAvailableSpace(targetDir, requiredFreeBytes, spaceProvider)
            }
            ensureRuntimeExecutablePermissions(targetDir)
            return writeAtomicReadyMarker(targetDir, version, component)
        }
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
            onProvisionCompleted = onProvisionCompleted,
            backendPreferenceProvider = {
                SettingsManager.globalInstance?.current?.runtimeBackend
                    ?: RuntimeBackendPreference.BIONIC_AICR
            }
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
