package com.aliceincradle.launcher.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.StoragePathProvider
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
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
class R8H2ProotWineWrapperTest {

    @Test
    fun prootWrapperBuildsBindMountsGuestEnvAndPreservesUnicodePaths() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8h2-proot").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native").apply { mkdirs() }

            val libProot = File(nativeDir, StoragePathProvider.PROOT_NATIVE_LIB_NAME).apply {
                writeText("proot-elf")
                setExecutable(true, false)
            }
            val libLoader = File(nativeDir, StoragePathProvider.PROOT_LOADER_NATIVE_LIB_NAME).apply {
                writeText("loader-elf")
                setExecutable(true, false)
            }
            val libLoader32 = File(nativeDir, StoragePathProvider.PROOT_LOADER32_NATIVE_LIB_NAME).apply {
                writeText("loader32-elf")
                setExecutable(true, false)
            }

            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )

            val wineBin = File(paths.wineRuntimeDir, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine-elf")
                setExecutable(true, false)
            }
            val wineserver = File(paths.wineRuntimeDir, "bin/wineserver").apply {
                writeText("wineserver-elf")
                setExecutable(true, false)
            }
            File(paths.wineRuntimeDir, "lib").mkdirs()

            val gameDir = File(root, "Games/0.26 中文 测试-AliceInCradle").apply { mkdirs() }
            val subDir = File(gameDir, "子目录 Game").apply { mkdirs() }
            val stubExe = File(subDir, "stub.exe").apply { writeText("MZ") }

            var capturedCmd: List<String> = emptyList()
            var capturedEnv: Map<String, String> = emptyMap()
            val logs = mutableListOf<String>()

            val backend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { mapOf("LANG" to "C.UTF-8") },
                processFactory = { cmd, _, env ->
                    capturedCmd = cmd
                    capturedEnv = env
                    MockProotProcess(stdout = "wine started via proot\n", stderr = "", code = 0)
                },
                ioDispatcher = Dispatchers.Unconfined
            )

            val result = backend.launch(
                RuntimeLaunchRequest(
                    gameRootDir = gameDir,
                    executableFile = stubExe,
                    onLog = { logs += it }
                )
            )

            assertTrue(result.success)
            assertEquals(0, result.exitCode)
            assertFalse(result.isPlaceholder)

            // Verify proot CLI flags & bind mounts
            assertEquals(libProot.canonicalPath, capturedCmd.first())
            assertTrue(capturedCmd.contains("-0"))
            assertTrue(capturedCmd.contains("--link2symlink"))
            val rootIdx = capturedCmd.indexOf("-r")
            assertTrue(rootIdx >= 0 && capturedCmd[rootIdx + 1] == "/")
            assertTrue(capturedCmd.contains("${wineBin.canonicalPath}:/usr/bin/wine"))
            assertTrue(capturedCmd.contains("${wineserver.canonicalPath}:/usr/bin/wineserver"))
            assertTrue(capturedCmd.contains("${paths.wineRuntimeDir.canonicalPath}:/wine"))
            assertTrue(capturedCmd.contains("${paths.winePrefixDir.canonicalPath}:/root/.wine"))
            assertTrue(capturedCmd.contains("${gameDir.canonicalPath}:/game"))
            assertTrue(capturedCmd.contains("${paths.prootTmpDir.canonicalPath}:/tmp"))

            // Verify trailing wine + Unicode relative game executable path as independent argv elements
            assertEquals("/usr/bin/wine", capturedCmd[capturedCmd.size - 2])
            assertEquals("/game/子目录 Game/stub.exe", capturedCmd.last())

            // Verify proot guest-view environment variables
            assertEquals(paths.prootTmpDir.canonicalPath, capturedEnv["PROOT_TMP_DIR"])
            assertEquals(libLoader.canonicalPath, capturedEnv["PROOT_LOADER"])
            assertEquals(libLoader32.canonicalPath, capturedEnv["PROOT_LOADER_32"])
            assertEquals("/root/.wine", capturedEnv["WINEPREFIX"])
            assertEquals("/usr/bin/wine", capturedEnv["WINELOADER"])
            assertEquals("/usr/bin/wineserver", capturedEnv["WINESERVER"])
            assertTrue(capturedEnv["PATH"]!!.contains("/usr/bin"))
            assertTrue(capturedEnv["PATH"]!!.contains("/wine/bin"))
            assertTrue(capturedEnv["LD_LIBRARY_PATH"]!!.contains("/wine/lib"))
            assertEquals("1", capturedEnv["FEX_X87REDUCEDPRECISION"])
            assertEquals("d3d11,dxgi=n,b", capturedEnv["WINEDLLOVERRIDES"])
            assertFalse("FEX_ROOTFS must stay omitted when deps/fex is empty", capturedEnv.containsKey("FEX_ROOTFS"))
            assertTrue(logs.any { it.contains("[OUT] wine started via proot") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun missingProotWhenRequiredOrEaccesErrorTriggersFriendlyFallbackMessage() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8h2-fallback").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native").apply { mkdirs() }

            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )
            File(paths.wineRuntimeDir, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine")
                setExecutable(true, false)
            }
            val gameDir = File(root, "Games/0.26-AliceInCradle").apply { mkdirs() }
            val stubExe = File(gameDir, "stub.exe").apply { writeText("MZ") }

            // Case 1: libproot.so absent with requireProotWrapper = true -> friendly fallback
            val missingProotBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { emptyMap() },
                requireProotWrapper = true,
                ioDispatcher = Dispatchers.Unconfined
            )
            val missingRes = missingProotBackend.launch(RuntimeLaunchRequest(gameDir, stubExe))
            assertFalse(missingRes.success)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_WX_EACCES, missingRes.errorCode)
            assertEquals("当前设备系统限制过严，无法执行外部容器，请尝试通过 Termux 运行", missingRes.message)

            // Case 2: libproot.so present, ProcessBuilder throws EACCES -> friendly fallback
            File(nativeDir, StoragePathProvider.PROOT_NATIVE_LIB_NAME).apply {
                writeText("proot")
                setExecutable(true, false)
            }
            val eaccesBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { emptyMap() },
                processFactory = { _, _, _ ->
                    throw IOException("Cannot run program \"libproot.so\": error=13, Permission denied")
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val eaccesRes = eaccesBackend.launch(RuntimeLaunchRequest(gameDir, stubExe))
            assertFalse(eaccesRes.success)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_WX_EACCES, eaccesRes.errorCode)
            assertEquals("当前设备系统限制过严，无法执行外部容器，请尝试通过 Termux 运行", eaccesRes.message)

            // Case 3: libproot.so runs but returns non-zero with Permission denied stderr -> friendly fallback + stderr retained
            val capturedLogs = mutableListOf<String>()
            val stderrBlockedBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { emptyMap() },
                processFactory = { _, _, _ ->
                    MockProotProcess(
                        stdout = "",
                        stderr = "proot error: execve(\"/usr/bin/wine\"): Permission denied\n",
                        code = 1
                    )
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val stderrRes = stderrBlockedBackend.launch(
                RuntimeLaunchRequest(gameDir, stubExe, onLog = { capturedLogs += it })
            )
            assertFalse(stderrRes.success)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_WX_EACCES, stderrRes.errorCode)
            assertEquals("当前设备系统限制过严，无法执行外部容器，请尝试通过 Termux 运行", stderrRes.message)
            assertTrue(capturedLogs.any { it.contains("proot error: execve") })
        } finally {
            root.deleteRecursively()
        }
    }

    private class MockProotProcess(
        stdout: String,
        stderr: String,
        private val code: Int
    ) : Process() {
        private val outStream = ByteArrayInputStream(stdout.toByteArray(StandardCharsets.UTF_8))
        private val errStream = ByteArrayInputStream(stderr.toByteArray(StandardCharsets.UTF_8))

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getInputStream(): InputStream = outStream
        override fun getErrorStream(): InputStream = errStream
        override fun waitFor(): Int = code
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
        override fun exitValue(): Int = code
        override fun destroy() = Unit
    }
}
