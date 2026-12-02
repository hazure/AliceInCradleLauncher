package com.aliceincradle.launcher.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.ProotExecutables
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.data.EnvVarValidationResult
import com.aliceincradle.launcher.data.SettingsManager
import com.aliceincradle.launcher.runtime.EnvironmentManager
import com.aliceincradle.launcher.runtime.FexWineEnvBuilder
import com.aliceincradle.launcher.runtime.WineRuntimeLayout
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
class TrUiAndSettingsManagerTest {

    @Test
    fun settingsManagerValidatesKeysProtectsCoreVarsAndAppliesLiveToEnvBuilder() {
        val manager = SettingsManager(prefs = null)

        // Guardrail #3: reject blank, whitespace, invalid chars, and protected system keys
        assertTrue(manager.putEnvVar("", "1") is EnvVarValidationResult.Invalid)
        assertTrue(manager.putEnvVar("BAD KEY", "1") is EnvVarValidationResult.Invalid)
        assertTrue(manager.putEnvVar("123_INVALID", "1") is EnvVarValidationResult.Invalid)
        assertTrue(manager.putEnvVar("WINEPREFIX", "/evil") is EnvVarValidationResult.Invalid)
        assertTrue(manager.removeEnvVar("PATH") is EnvVarValidationResult.Invalid)
        assertTrue(manager.removeEnvVar("WINEPREFIX") is EnvVarValidationResult.Invalid)

        // Valid custom env var + quick toggles
        assertTrue(manager.putEnvVar("CUSTOM_FEX_FLAG", "42") is EnvVarValidationResult.Valid)
        manager.setShowDxvkHud(false)
        manager.setEnableAudioDriver(true)
        manager.setEnableNoExecHack(false)

        val root = Files.createTempDirectory("aicl-tr-env-live").toFile()
        try {
            val depsDir = File(root, "deps").apply { mkdirs() }
            val depsFexDir = File(depsDir, "fex").apply { mkdirs() }
            val wineRoot = File(root, "runtime/wine").apply { mkdirs() }
            val wineBin = File(wineRoot, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine")
                setExecutable(true, false)
            }
            val winePrefix = File(root, "runtime/wineprefix").apply { mkdirs() }
            val gameDir = File(root, "Games/0.26").apply { mkdirs() }
            val prootBin = File(root, "native/libproot.so").apply {
                parentFile?.mkdirs()
                writeText("proot")
                setExecutable(true, false)
            }
            val prootTmp = File(root, "cache/proot_tmp").apply { mkdirs() }
            val layout = WineRuntimeLayout(
                runtimeRoot = wineRoot,
                wineBinary = wineBin,
                wineserverBinary = null,
                libDir = File(wineRoot, "lib").apply { mkdirs() },
                arm64ecFexDll = null,
                wow64FexDll = null,
                versionLabel = "hangover-11.16",
                reusedExisting = true
            )

            val built = FexWineEnvBuilder.build(
                wineLayout = layout,
                depsDir = depsDir,
                depsFexDir = depsFexDir,
                winePrefixDir = winePrefix,
                gameRootDir = gameDir,
                baseEnv = emptyMap(),
                prootExecutables = ProotExecutables(proot = prootBin, loader = null, loader32 = null),
                prootTmpDir = prootTmp,
                settingsManager = manager
            )

            assertEquals("42", built.env["CUSTOM_FEX_FLAG"])
            assertFalse("DXVK_HUD must be removed when toggle is off", built.env.containsKey("DXVK_HUD"))
            assertEquals("d3d11,dxgi=n,b", built.env["WINEDLLOVERRIDES"])
            assertFalse("LD_PRELOAD must be removed when noexec_hack toggle is off", built.env.containsKey("LD_PRELOAD"))

            // Restore defaults -> restores DXVK_HUD=fps, audio disabled, and LD_PRELOAD
            manager.restoreDefaultEnvVars()
            val builtDefault = FexWineEnvBuilder.build(
                wineLayout = layout,
                depsDir = depsDir,
                depsFexDir = depsFexDir,
                winePrefixDir = winePrefix,
                gameRootDir = gameDir,
                baseEnv = emptyMap(),
                prootExecutables = ProotExecutables(proot = prootBin, loader = null, loader32 = null),
                prootTmpDir = prootTmp,
                settingsManager = manager
            )
            assertEquals("fps", builtDefault.env["DXVK_HUD"])
            assertEquals("d3d11,dxgi=n,b;winepulse.drv,winealsa.drv=d", builtDefault.env["WINEDLLOVERRIDES"])
            assertFalse("LD_PRELOAD must remain absent under targetSdk=28", builtDefault.env.containsKey("LD_PRELOAD"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun logLineParserCapsAt3000LinesAndClassifiesLevelsAndExitMarkers() {
        val huge = (1..3500).map { i -> "[INFO] line-$i" }
        val filtered = LogLineParser.parseAndFilter(huge, query = "", levelFilter = LogLevelFilter.ALL)
        assertEquals(LogLineParser.MAX_VISIBLE_LOG_LINES, filtered.size)
        assertEquals("[INFO] line-501", filtered.first().raw)
        assertEquals("[INFO] line-3500", filtered.last().raw)

        val normalExit = LogLineParser.parseLine("[EXIT] 游戏进程正常退出 (exitCode=0)")
        assertTrue(normalExit.isNormalExit)
        assertFalse(normalExit.isCrashExit)

        val crashExit = LogLineParser.parseLine("[ERR][CRASH] segfault in unityplayer.dll")
        assertTrue(crashExit.isCrashExit)
        assertEquals(LogLevelFilter.ERROR, crashExit.level)
    }

    @Test
    fun rebuildWinePrefixAndClearCacheOperateSafely() = runBlocking {
        val root = Files.createTempDirectory("aicl-tr-storage").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir }
            )
            val wineBin = File(paths.wineRuntimeDir, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine")
            }
            val prefixFile = File(paths.winePrefixDir, "drive_c/test.txt").apply {
                parentFile?.mkdirs()
                writeText("prefix")
            }
            val cacheJunk = File(cacheDir, "temp_download.part").apply { writeBytes(ByteArray(4096)) }

            val rebuildRes = EnvironmentManager.resetWinePrefixOnly(paths, Dispatchers.Unconfined)
            assertTrue(rebuildRes.success)
            assertFalse(prefixFile.exists())
            assertTrue("Wine binary must remain intact when rebuilding prefix only", wineBin.isFile)

            val beforeSize = EnvironmentManager.calculateCacheSizeBytes(paths, Dispatchers.Unconfined)
            assertTrue(beforeSize >= 4096L)
            val freed = EnvironmentManager.clearCacheDir(paths, Dispatchers.Unconfined)
            assertTrue(freed >= 4096L)
            assertFalse(cacheJunk.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
