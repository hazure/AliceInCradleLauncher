package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.StoragePathProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class R9XvfbFbdirBridgeTest {

    @Test
    fun buildProotXvfbArgvIncludesSoftCodedFbdir() {
        val root = Files.createTempDirectory("aicl-r9-xvfb-argv").toFile()
        try {
            val proot = File(root, "libproot.so").apply { writeText("proot") }
            val x11Tmp = File(root, "x11_tmp").apply { mkdirs() }
            val shmDir = File(root, "shm").apply { mkdirs() }
            val miniLibs = File(root, "mini-libs").apply { mkdirs() }
            File(miniLibs, "bin").mkdirs()
            File(miniLibs, "bin/Xvfb").writeText("xvfb")

            val customLayout = ProotGuestLayoutConfig(
                guestShmDir = "/dev/custom_shm",
                guestXvfbScreenFileName = "Xvfb_screen0"
            )
            val cmd = GamePathValidator.buildProotXvfbArgv(
                prootBinary = proot,
                x11TmpDir = x11Tmp,
                miniLibsDir = miniLibs,
                guestLayout = customLayout,
                shmDir = shmDir
            )
            val fbdirIdx = cmd.indexOf("-fbdir")
            assertTrue("Xvfb argv must contain -fbdir", fbdirIdx >= 0)
            assertEquals("/dev/custom_shm", cmd[fbdirIdx + 1])
            assertTrue(cmd.contains("${shmDir.canonicalPath}:/dev/custom_shm"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun backendExposesShmFramebufferDescriptorDuringLaunchAndResetsOnExit() = runBlocking {
        val root = Files.createTempDirectory("aicl-r9-backend-fbdir").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native").apply { mkdirs() }
            val gameDir = File(root, "game").apply { mkdirs() }
            val stubExe = File(gameDir, "stub.exe").apply { writeText("MZ") }

            File(nativeDir, "libproot.so").apply {
                writeText("#!/bin/sh\nexit 0\n")
                setExecutable(true, false)
            }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )
            File(paths.wineRuntimeDir, "bin").mkdirs()
            File(paths.wineRuntimeDir, "bin/wine").apply {
                writeText("#!/bin/sh\nexit 0\n")
                setExecutable(true, false)
            }
            File(paths.winePrefixDir, ".aicl_wineprefix_ready").writeText("1")
            File(paths.miniLibsDir, "bin").mkdirs()
            File(paths.miniLibsDir, "bin/Xvfb").writeText("xvfb")

            val observedDescriptors = mutableListOf<RuntimeDisplayDescriptor>()
            val logs = mutableListOf<String>()
            val backend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                manageXvfb = true,
                manageForegroundWineserver = false,
                manageWinebootInit = false,
                xvfbReadyTimeoutMs = 2_000L,
                xvfbPollIntervalMs = 20L,
                ioDispatcher = Dispatchers.Unconfined,
                processFactory = { cmd, _, _ ->
                    if (cmd.any { it.contains("exec /usr/bin/Xvfb") }) {
                        val x11Unix = File(paths.x11TmpDir, ".X11-unix").apply { mkdirs() }
                        File(x11Unix, "X0").writeText("sock")
                        fakeProcess(exitCode = 0, aliveUntilDestroy = true)
                    } else {
                        fakeProcess(exitCode = 0, aliveUntilDestroy = false)
                    }
                }
            )

            val result = backend.launch(
                RuntimeLaunchRequest(
                    gameRootDir = gameDir,
                    executableFile = stubExe,
                    onLog = { logs += it },
                    onDisplayStateChanged = { observedDescriptors += it }
                )
            )
            assertTrue(result.success)
            assertTrue(observedDescriptors.size >= 2)
            val activeDesc = observedDescriptors.first()
            val expectedFbFile = File(paths.shmDir, "Xvfb_screen0")
            assertEquals(RuntimeDisplayDescriptor.KIND_XVFB_FBDIR, activeDesc.kind)
            assertEquals(expectedFbFile.absolutePath, activeDesc.framebufferFile?.absolutePath)
            assertTrue(activeDesc.isActive)
            assertFalse(observedDescriptors.last().isActive)
            assertNull(backend.currentDisplayDescriptor())
            assertTrue(logs.any { it.contains(expectedFbFile.absolutePath) })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun unityPlayerLogScannerReadsLatestNonEmptyLogUpTo20Lines() {
        val root = Files.createTempDirectory("aicl-r9-unity-log").toFile()
        try {
            val prefixDir = File(root, "wineprefix")
            val playerLog = File(prefixDir, "drive_c/users/root/AppData/LocalLow/Team/Alice/Player.log")
            playerLog.parentFile?.mkdirs()
            val allLines = (1..30).map { idx -> "Unity log line #$idx" }
            playerLog.writeText(allLines.joinToString("\n"))

            val summary = UnityPlayerLogScanner.scanSummary(prefixDir)
            assertNotNull(summary)
            assertEquals(playerLog.absolutePath, summary!!.file.absolutePath)
            assertEquals(20, summary.lines.size)
            assertEquals("Unity log line #1", summary.lines.first())
            assertEquals("Unity log line #20", summary.lines.last())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun fakeProcess(exitCode: Int, aliveUntilDestroy: Boolean): Process = object : Process() {
        @Volatile
        private var destroyed = false
        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getErrorStream(): InputStream = ByteArrayInputStream("ok\n".toByteArray(StandardCharsets.UTF_8))
        override fun waitFor(): Int = exitCode
        override fun exitValue(): Int {
            if (aliveUntilDestroy && !destroyed) throw IllegalThreadStateException("still alive")
            return exitCode
        }
        override fun destroy() {
            destroyed = true
        }
    }
}
