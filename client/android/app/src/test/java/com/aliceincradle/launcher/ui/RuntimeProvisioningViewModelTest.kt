package com.aliceincradle.launcher.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.AicpBuildMode
import com.aliceincradle.launcher.capability.DependencyAssetSpec
import com.aliceincradle.launcher.capability.RuntimeDepsManifest
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.runtime.AICPClient
import com.aliceincradle.launcher.runtime.AssetHttpTransport
import com.aliceincradle.launcher.runtime.GameRuntimeBackend
import com.aliceincradle.launcher.runtime.HttpStreamResponse
import com.aliceincradle.launcher.runtime.OverallEnvironmentState
import com.aliceincradle.launcher.runtime.RuntimeAssetDownloader
import com.aliceincradle.launcher.runtime.RuntimeAutoProvisioner
import com.aliceincradle.launcher.runtime.RuntimeLaunchRequest
import com.aliceincradle.launcher.runtime.RuntimeLaunchResult
import com.aliceincradle.launcher.runtime.RuntimeProvisioningTest
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class RuntimeProvisioningViewModelTest {

    @Test
    fun missingAicpShowsUninitializedInterceptsPatchAndAutoContinuesAfterDownload() {
        val root = Files.createTempDirectory("aicl-r8-vm-patch").toFile()
        try {
            val fixture = createProvisionFixture(root)
            val aicpClient = AICPClient(
                binaryResolver = { fixture.paths.resolveAicpBinary() },
                processFactory = { _, _ ->
                    FakeProc(
                        stdout = """{"schemaVersion":2,"command":"apply","success":true,"data":{"ok":true,"patchId":"unmosaic","patchVersion":"1.0","gameDir":"/g","dryRun":false,"changedCount":1,"durationMs":10},"timestamp":"2026-12-01T00:00:00Z"}""",
                        stderr = "[PROGRESS] 100% (done)\n",
                        exitCode = 0
                    )
                },
                ioDispatcher = Dispatchers.Unconfined
            )

            val vm = MainViewModel(
                ioDispatcher = Dispatchers.Unconfined,
                autoFetchCatalog = false,
                aicpClientOverride = aicpClient,
                runtimeProvisionerOverride = fixture.provisioner
            )

            // Startup must show UNINITIALIZED, never a dead red ERROR.
            assertEquals(OverallEnvironmentState.UNINITIALIZED, vm.uiState.value.environmentProvision.overallState)
            assertEquals(AicpPatchPhase.IDLE, vm.uiState.value.aicpPatch.phase)

            // Tapping Apply Patch triggers dynamic interception confirmation dialog.
            vm.applyAicpPatch(manifestPath = "/tmp/m.json", gameDir = "/tmp/g")
            assertTrue(vm.uiState.value.environmentProvision.pendingConfirmAction is PendingEnvironmentAction.ApplyPatch)
            assertEquals(3, vm.uiState.value.environmentProvision.missingComponentNames.size)
            assertEquals(AicpPatchPhase.IDLE, vm.uiState.value.aicpPatch.phase)

            // Confirming auto-download provisions all missing deps, turns state to READY, and chains Apply Patch!
            vm.confirmAutoProvision()
            assertNull(vm.uiState.value.environmentProvision.pendingConfirmAction)
            assertEquals(OverallEnvironmentState.READY, vm.uiState.value.environmentProvision.overallState)
            assertEquals(AicpPatchPhase.SUCCESS, vm.uiState.value.aicpPatch.phase)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun launchGameInterceptsWhenUninitializedAndAutoLaunchesAfterConfirm() {
        val root = Files.createTempDirectory("aicl-r8-vm-launch").toFile()
        try {
            val fixture = createProvisionFixture(root)
            val gameDir = File(root, "Games/0.26-AliceInCradle").apply { mkdirs() }
            val stubExe = File(gameDir, "stub.exe").apply { writeText("MZ") }

            val backend = object : GameRuntimeBackend {
                override val backendId: String = "mock_wine_r8"
                override val displayName: String = "Mock FEX+Wine"
                override val priority: Int = 99
                override fun isAvailable(): Boolean = true
                override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult {
                    request.onLog("[OUT] game launched cleanly")
                    return RuntimeLaunchResult(true, backendId, "游戏进程正常退出 (exitCode=0)", isPlaceholder = false, exitCode = 0)
                }
            }

            val vm = MainViewModel(
                ioDispatcher = Dispatchers.Unconfined,
                autoFetchCatalog = false,
                gameRuntimeBackendOverride = backend,
                runtimeProvisionerOverride = fixture.provisioner
            )

            vm.launchGame(gameDirOverride = gameDir, executableOverride = stubExe)
            assertTrue(vm.uiState.value.environmentProvision.pendingConfirmAction is PendingEnvironmentAction.LaunchGame)
            assertEquals(GameLaunchPhase.IDLE, vm.uiState.value.gameRuntime.phase)

            vm.confirmAutoProvision()
            assertEquals(OverallEnvironmentState.READY, vm.uiState.value.environmentProvision.overallState)
            assertEquals(GameLaunchPhase.EXITED, vm.uiState.value.gameRuntime.phase)
            assertEquals(0, vm.uiState.value.gameRuntime.exitCode)
            assertTrue(vm.uiState.value.gameRuntime.logs.any { it.contains("game launched cleanly") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun failedProvisionDegradesToRetryableFailedStateWithSnackbar() {
        val root = Files.createTempDirectory("aicl-r8-vm-fail").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val paths = StoragePathProvider(filesDirProvider = { filesDir }, cacheDirProvider = { cacheDir })
            val failingProvisioner = RuntimeAutoProvisioner(
                pathProvider = paths,
                buildMode = AicpBuildMode.RELEASE_ON_DEMAND,
                downloader = RuntimeAssetDownloader(
                    transport = object : AssetHttpTransport {
                        override fun open(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpStreamResponse =
                            HttpStreamResponse(503, 0L)
                    },
                    ioDispatcher = Dispatchers.Unconfined
                ),
                ioDispatcher = Dispatchers.Unconfined
            )

            val vm = MainViewModel(
                ioDispatcher = Dispatchers.Unconfined,
                autoFetchCatalog = false,
                runtimeProvisionerOverride = failingProvisioner
            )
            vm.requestEnvironmentInitialization()

            val envState = vm.uiState.value.environmentProvision
            assertEquals(OverallEnvironmentState.FAILED, envState.overallState)
            assertFalse(envState.isProvisioning)
            assertNotNull(envState.errorMessage)
            assertTrue(envState.snackbarMessage?.contains("环境初始化失败") == true)

            vm.consumeEnvironmentSnackbar()
            assertNull(vm.uiState.value.environmentProvision.snackbarMessage)
        } finally {
            root.deleteRecursively()
        }
    }

    private data class ProvisionFixture(
        val paths: StoragePathProvider,
        val provisioner: RuntimeAutoProvisioner
    )

    private fun createProvisionFixture(root: File): ProvisionFixture {
        val filesDir = File(root, "files").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val paths = StoragePathProvider(filesDirProvider = { filesDir }, cacheDirProvider = { cacheDir })

        val aicpBytes = "#!/bin/sh\necho ok\n".toByteArray()
        val wineTarGz = RuntimeProvisioningTest.buildTarGzBytes(
            listOf(
                RuntimeProvisioningTest.Companion.TarBuildEntry("wine/bin/wine", "#!/bin/sh\n".toByteArray(), mode = 0x1ED),
                RuntimeProvisioningTest.Companion.TarBuildEntry("wine/lib/wine/aarch64-windows/libarm64ecfex.dll", "ec".toByteArray(), mode = 0x1A4)
            )
        )
        val dxvkTarGz = RuntimeProvisioningTest.buildTarGzBytes(
            listOf(
                RuntimeProvisioningTest.Companion.TarBuildEntry("dxvk/x64/d3d11.dll", "d3d11".toByteArray(), mode = 0x1A4),
                RuntimeProvisioningTest.Companion.TarBuildEntry("dxvk/x64/dxgi.dll", "dxgi".toByteArray(), mode = 0x1A4)
            )
        )
        val manifest = RuntimeDepsManifest(
            schemaVersion = 1,
            aicp = DependencyAssetSpec("aicp", "AICP 补丁引擎", "1.0", "aicp", "https://mock.test/aicp", expectedSha256 = RuntimeProvisioningTest.sha256Hex(aicpBytes)),
            wine = DependencyAssetSpec("wine", "Wine 运行时", "11.16", "wine.tar.gz", "https://mock.test/wine.tar.gz", expectedSha256 = RuntimeProvisioningTest.sha256Hex(wineTarGz)),
            dxvk = DependencyAssetSpec("dxvk", "DXVK 图形库", "3.2", "dxvk.tar.gz", "https://mock.test/dxvk.tar.gz", expectedSha256 = RuntimeProvisioningTest.sha256Hex(dxvkTarGz), extractAllowList = listOf("d3d11.dll", "dxgi.dll"))
        )
        val transport = object : AssetHttpTransport {
            override fun open(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpStreamResponse {
                val data = when (url) {
                    "https://mock.test/aicp" -> aicpBytes
                    "https://mock.test/wine.tar.gz" -> wineTarGz
                    "https://mock.test/dxvk.tar.gz" -> dxvkTarGz
                    else -> return HttpStreamResponse(404, 0L)
                }
                return HttpStreamResponse(200, data.size.toLong(), bodyStream = ByteArrayInputStream(data))
            }
        }
        val provisioner = RuntimeAutoProvisioner(
            pathProvider = paths,
            buildMode = AicpBuildMode.RELEASE_ON_DEMAND,
            manifestProvider = { manifest },
            downloader = RuntimeAssetDownloader(transport = transport, ioDispatcher = Dispatchers.Unconfined),
            ioDispatcher = Dispatchers.Unconfined
        )
        return ProvisionFixture(paths, provisioner)
    }

    private class FakeProc(
        stdout: String,
        stderr: String,
        private val exitCode: Int
    ) : Process() {
        private val outStream = ByteArrayInputStream(stdout.toByteArray(StandardCharsets.UTF_8))
        private val errStream = ByteArrayInputStream(stderr.toByteArray(StandardCharsets.UTF_8))

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getInputStream(): InputStream = outStream
        override fun getErrorStream(): InputStream = errStream
        override fun waitFor(): Int = exitCode
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
        override fun exitValue(): Int = exitCode
        override fun destroy() = Unit
    }
}
