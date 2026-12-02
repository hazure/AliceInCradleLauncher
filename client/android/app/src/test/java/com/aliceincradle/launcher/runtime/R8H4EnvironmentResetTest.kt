package com.aliceincradle.launcher.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.ui.MainViewModel
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
class R8H4EnvironmentResetTest {

    @Test
    fun resetEnvironmentDeletesRuntimeDirsSafelyAndPreservesGamesAndDeps() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8h4-reset").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir }
            )

            // Populate runtime dirs to be cleaned
            val wineBin = File(paths.wineRuntimeDir, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine-elf")
            }
            val prefixSystem = File(paths.winePrefixDir, "drive_c/windows/system32/d3d11.dll").apply {
                parentFile?.mkdirs()
                writeText("dxvk")
            }
            val miniLibSo = File(paths.miniLibsDir, "lib/ld-linux-aarch64.so.1").apply {
                parentFile?.mkdirs()
                writeText("ld-linux")
            }
            val symlinkAlias = File(paths.miniLibsDir, "lib/libpulse.so")
            Files.createSymbolicLink(symlinkAlias.toPath(), File("libpulse.so.0").toPath())

            // Populate preserved user/game assets that MUST NOT be deleted
            val gameExe = File(paths.gamesDir, "0.26-AliceInCradle/AliceInCradle.exe").apply {
                parentFile?.mkdirs()
                writeText("MZ")
            }
            val depsArchive = File(paths.depsWineDir, "wine.tar.gz").apply {
                parentFile?.mkdirs()
                writeText("archive")
            }

            val first = EnvironmentManager.resetEnvironment(paths, ioDispatcher = Dispatchers.Unconfined)
            assertTrue(first.success)
            assertTrue(first.failedDirectories.isEmpty())
            assertEquals(listOf("wine", "wineprefix", "mini-libs"), first.clearedDirectories)

            assertFalse("wineRuntimeDir must be deleted", wineBin.exists())
            assertFalse("winePrefixDir must be deleted", prefixSystem.exists())
            assertFalse("miniLibsDir must be deleted", miniLibSo.exists())
            assertFalse("wine dir itself must be deleted", File(filesDir, "runtime/wine").exists())
            assertFalse("wineprefix dir itself must be deleted", File(filesDir, "runtime/wineprefix").exists())
            assertFalse("mini-libs dir itself must be deleted", File(filesDir, "runtime/mini-libs").exists())

            // Preserved assets remain untouched
            assertTrue("Game executable must remain intact", gameExe.isFile)
            assertTrue("Downloaded deps archive must remain intact", depsArchive.isFile)

            // Second reset is idempotent when dirs are already absent
            val second = EnvironmentManager.resetEnvironment(paths, ioDispatcher = Dispatchers.Unconfined)
            assertTrue(second.success)
            assertTrue(second.failedDirectories.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun viewModelResetEnvironmentResetsStateMachineToUninitialized() {
        val root = Files.createTempDirectory("aicl-r8h4-vm-reset").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir }
            )

            File(paths.wineRuntimeDir, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine")
            }
            File(paths.winePrefixDir, "system.reg").writeText("reg")
            File(paths.miniLibsDir, "lib/libc.so.6").apply {
                parentFile?.mkdirs()
                writeText("libc")
            }

            val vm = MainViewModel(
                ioDispatcher = Dispatchers.Unconfined,
                autoFetchCatalog = false,
                storagePathProviderOverride = paths
            )

            vm.requestResetEnvironment()
            assertTrue(vm.uiState.value.environmentProvision.showResetConfirmDialog)

            vm.resetEnvironment()

            val envState = vm.uiState.value.environmentProvision
            assertFalse(envState.showResetConfirmDialog)
            assertFalse(envState.isResetting)
            assertEquals(OverallEnvironmentState.UNINITIALIZED, envState.overallState)
            assertTrue(envState.components.all { it.state == ComponentReadinessState.UNINITIALIZED })
            assertTrue(envState.snackbarMessage?.contains("运行环境已重置") == true)
            assertFalse(File(filesDir, "runtime/wine").exists())
            assertFalse(File(filesDir, "runtime/wineprefix").exists())
            assertFalse(File(filesDir, "runtime/mini-libs").exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
