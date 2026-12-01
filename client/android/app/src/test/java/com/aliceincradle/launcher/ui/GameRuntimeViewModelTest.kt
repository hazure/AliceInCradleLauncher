package com.aliceincradle.launcher.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.runtime.GameRuntimeBackend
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
