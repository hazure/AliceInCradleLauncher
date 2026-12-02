package com.aliceincradle.launcher.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.display.GameCrashLogStore
import com.aliceincradle.launcher.runtime.GameRuntimeBackend
import com.aliceincradle.launcher.runtime.RuntimeDisplayDescriptor
import com.aliceincradle.launcher.runtime.RuntimeLaunchRequest
import com.aliceincradle.launcher.runtime.RuntimeLaunchResult
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class GameRuntimeViewModelTest {

    @Test
    fun launchGameStreamsLogsAndTracksExitCodeAndConsoleControls() {
        val root = Files.createTempDirectory("aicl-vm-runtime-ok").toFile()
        try {
            val stubExe = File(root, "stub.exe").apply { writeText("MZ") }
            val fakeBackend = object : GameRuntimeBackend {
                override val backendId: String = "test_fex_wine"
                override val displayName: String = "Test FEX+Wine"
                override val priority: Int = 99
                override fun isAvailable(): Boolean = true
                override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult {
                    request.onLog("[OUT] boot sequence")
                    request.onLog("[ERR] dxvk initialized")
                    return RuntimeLaunchResult(
                        success = true,
                        backendId = backendId,
                        message = "游戏进程正常退出 (exitCode=0)",
                        isPlaceholder = false,
                        exitCode = 0
                    )
                }
            }

            val vm = MainViewModel(
                ioDispatcher = Dispatchers.Unconfined,
                autoFetchCatalog = false,
                gameRuntimeBackendOverride = fakeBackend
            )
            vm.launchGame(gameDirOverride = root, executableOverride = stubExe)

            val state = vm.uiState.value.gameRuntime
            assertEquals(GameLaunchPhase.EXITED, state.phase)
            assertEquals(0, state.exitCode)
            assertTrue(state.isConsoleVisible)
            assertTrue(state.logs.any { it.contains("[OUT] boot sequence") })
            assertTrue(state.logs.any { it.contains("[ERR] dxvk initialized") })

            vm.clearRuntimeLogs()
            assertTrue(vm.uiState.value.gameRuntime.logs.isEmpty())

            vm.dismissRuntimeConsole()
            assertFalse(vm.uiState.value.gameRuntime.isConsoleVisible)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun launchGameTracksDisplayStateTogglesLogPanelAndPrintsUnityPlayerLogSummary() {
        val root = Files.createTempDirectory("aicl-vm-r9-bridge").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val gameDir = File(root, "game").apply { mkdirs() }
            val stubExe = File(gameDir, "stub.exe").apply { writeText("MZ") }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir }
            )
            val fbFile = File(paths.shmDir, "Xvfb_screen0").apply { writeText("stub-fb") }
            val playerLog = File(paths.winePrefixDir, "drive_c/users/root/AppData/LocalLow/Alice/Player.log")
            playerLog.parentFile?.mkdirs()
            playerLog.writeText((1..25).joinToString("\n") { "Player line $it" })

            val fakeBackend = object : GameRuntimeBackend {
                override val backendId: String = "test_r9_display"
                override val displayName: String = "Test R9 Display"
                override val priority: Int = 99
                override fun isAvailable(): Boolean = true
                override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult {
                    request.onDisplayStateChanged(
                        RuntimeDisplayDescriptor(
                            kind = RuntimeDisplayDescriptor.KIND_XVFB_FBDIR,
                            framebufferFile = fbFile,
                            isActive = true,
                            winePrefixDir = paths.winePrefixDir
                        )
                    )
                    kotlinx.coroutines.delay(150L)
                    return RuntimeLaunchResult(
                        success = true,
                        backendId = backendId,
                        message = "游戏进程正常退出 (exitCode=0)",
                        exitCode = 0
                    )
                }
            }

            val vm = MainViewModel(
                ioDispatcher = Dispatchers.IO,
                autoFetchCatalog = false,
                gameRuntimeBackendOverride = fakeBackend,
                storagePathProviderOverride = paths,
                unityPlayerLogProbeDelayMs = 20L
            )
            assertTrue(vm.uiState.value.gameRuntime.isLogPanelExpanded)
            vm.toggleRuntimeLogPanel()
            assertFalse(vm.uiState.value.gameRuntime.isLogPanelExpanded)
            vm.toggleRuntimeLogPanel()
            assertTrue(vm.uiState.value.gameRuntime.isLogPanelExpanded)

            vm.launchGame(gameDirOverride = gameDir, executableOverride = stubExe)
            val deadlineMs = System.currentTimeMillis() + 3_000L
            while (vm.uiState.value.gameRuntime.phase != GameLaunchPhase.EXITED &&
                System.currentTimeMillis() < deadlineMs
            ) {
                Thread.sleep(10L)
            }
            val state = vm.uiState.value.gameRuntime
            assertEquals(GameLaunchPhase.EXITED, state.phase)
            assertEquals(fbFile.absolutePath, state.framebufferPath)
            assertEquals(RuntimeDisplayDescriptor.KIND_XVFB_FBDIR, state.displayKind)
            assertFalse(state.isDisplayActive)
            assertTrue("logs=${state.logs}", state.logs.any { it.contains("检测到 Unity Player.log") })
            assertTrue(state.logs.any { it.contains("Player line 1") })
            assertTrue(state.logs.any { it.contains("Player line 20") })
            assertFalse(state.logs.any { it.contains("Player line 21") })

            GameCrashLogStore.writeCrash(
                crashLogFile = paths.gameCrashLogFile,
                processName = ":game",
                threadName = "main",
                throwable = RuntimeException("test crash trace")
            )
            vm.openRuntimeConsole()
            assertTrue(vm.uiState.value.gameRuntime.logs.any { it.contains("test crash trace") })
            assertFalse(paths.gameCrashLogFile.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun launchGameDegradesGracefullyWhenBackendFailsOrGameMissing() {
        val root = Files.createTempDirectory("aicl-vm-runtime-err").toFile()
        try {
            val stubExe = File(root, "stub.exe").apply { writeText("MZ") }
            val failingBackend = object : GameRuntimeBackend {
                override val backendId: String = "test_fex_fail"
                override val displayName: String = "Test Fail"
                override val priority: Int = 99
                override fun isAvailable(): Boolean = true
                override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult {
                    request.onLog("[ERROR] wine binary missing")
                    return RuntimeLaunchResult(
                        success = false,
                        backendId = backendId,
                        message = "未找到 Wine 运行时压缩包",
                        isPlaceholder = false,
                        exitCode = 1
                    )
                }
            }

            val vm = MainViewModel(
                ioDispatcher = Dispatchers.Unconfined,
                autoFetchCatalog = false,
                gameRuntimeBackendOverride = failingBackend
            )
            vm.launchGame(gameDirOverride = root, executableOverride = stubExe)

            val state = vm.uiState.value.gameRuntime
            assertEquals(GameLaunchPhase.FAILED, state.phase)
            assertEquals(1, state.exitCode)
            assertTrue(state.snackbarMessage?.contains("Wine") == true)

            vm.consumeRuntimeSnackbar()
            assertEquals(null, vm.uiState.value.gameRuntime.snackbarMessage)
        } finally {
            root.deleteRecursively()
        }
    }
}
