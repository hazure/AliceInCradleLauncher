package com.aliceincradle.launcher.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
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
class R11AicrAndDualBackendTest {

    @Test
    fun aicrClientParsesProbeInitLaunchStopNdjsonAndStderrConcurrently() = runBlocking {
        val root = Files.createTempDirectory("aicl-r11-aicr").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native").apply { mkdirs() }
            val fakeBin = File(nativeDir, "libaicr.so").apply {
                writeText("bin")
                setExecutable(true, false)
            }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )

            val capturedCmds = mutableListOf<List<String>>()
            val client = AicrClient(
                pathProvider = paths,
                binaryProvider = { fakeBin },
                ioDispatcher = Dispatchers.Unconfined,
                processFactory = { cmd, _ ->
                    capturedCmds += cmd
                    val sub = cmd.getOrNull(1).orEmpty()
                    val stdoutLine = """{"schemaVersion":1,"command":"$sub","event":"result","success":true,"data":{"ok":true},"timestamp":"2026-12-02T00:00:00Z"}""" + "\n"
                    fakeProcess(stdout = stdoutLine, stderr = "[$sub] stderr diag\n", exitCode = 0)
                }
            )

            assertTrue(client.isAvailable())

            val logs = mutableListOf<String>()
            val probeRes = client.probe(paths.bionicWineDir, vendorHint = "Adreno", onLog = { logs += it })
            assertTrue(probeRes.isSuccess)
            assertEquals("probe", probeRes.lastResultEvent?.command)

            val initRes = client.init(paths.bionicWineDir, paths.winePrefixDir, onLog = { logs += it })
            assertTrue(initRes.isSuccess)
            assertEquals("init", initRes.lastResultEvent?.command)

            val gameDir = File(root, "game").apply { mkdirs() }
            val exe = File(gameDir, "stub.exe").apply { writeText("MZ") }
            val pidFile = File(paths.dacSocketDir, "test.pid")
            val launchRes = client.launch(
                sessionId = "s-1",
                displaySocketPath = File(paths.dacSocketDir, "d.sock").absolutePath,
                inputSocketPath = File(paths.dacSocketDir, "i.sock").absolutePath,
                fullscreen = true,
                runtimeDir = paths.bionicWineDir,
                prefixDir = paths.winePrefixDir,
                gameRootDir = gameDir,
                executableFile = exe,
                pidFile = pidFile,
                onLog = { logs += it }
            )
            assertTrue(launchRes.isSuccess)
            assertEquals("launch", launchRes.lastResultEvent?.command)

            val stopRes = client.stop(pidFile, onLog = { logs += it })
            assertTrue(stopRes.isSuccess)
            assertEquals("stop", stopRes.lastResultEvent?.command)
            assertEquals(4, capturedCmds.size)
            assertTrue(logs.any { it.contains("[probe] stderr diag") })
            assertTrue(logs.any { it.contains("[launch] stderr diag") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun dualBackendRegistryPrefersBionicWhenReadyAndFallsBackToFexWine() {
        val root = Files.createTempDirectory("aicl-r11-dual").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native").apply { mkdirs() }
            val fakeAicr = File(nativeDir, "libaicr.so").apply {
                writeText("bin")
                setExecutable(true, false)
            }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )
            // Prepare FexWine runtime availability
            File(paths.wineRuntimeDir, "bin").mkdirs()
            File(paths.wineRuntimeDir, "bin/wine").apply {
                writeText("wine")
                setExecutable(true, false)
            }

            val fexBackend = FexWineGameRuntimeBackend(paths)
            val bionicBackend = BionicAicrGameRuntimeBackend(
                pathProvider = paths,
                aicrClient = AicrClient(paths, binaryProvider = { fakeAicr })
            )

            GameRuntimeBackendRegistry.register(fexBackend)
            GameRuntimeBackendRegistry.register(bionicBackend)
            try {
                // Before deps/bionic_wine/bin/wine exists, FexWine is selected
                assertFalse(bionicBackend.isAvailable())
                assertEquals(FexWineGameRuntimeBackend.BACKEND_ID, GameRuntimeBackendRegistry.resolveBestBackend()?.backendId)

                // Once deps/bionic_wine/bin/wine exists, BionicAicr (priority 120) takes precedence
                File(paths.bionicWineDir, "bin").mkdirs()
                File(paths.bionicWineDir, "bin/wine").writeText("bionic-wine")
                assertTrue(bionicBackend.isAvailable())
                val best = GameRuntimeBackendRegistry.resolveBestBackend()
                assertNotNull(best)
                assertEquals(BionicAicrGameRuntimeBackend.BACKEND_ID, best?.backendId)
            } finally {
                GameRuntimeBackendRegistry.unregister(bionicBackend.backendId)
                GameRuntimeBackendRegistry.unregister(fexBackend.backendId)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun fakeProcess(stdout: String, stderr: String, exitCode: Int): Process = object : Process() {
        private val outStream = ByteArrayInputStream(stdout.toByteArray(StandardCharsets.UTF_8))
        private val errStream = ByteArrayInputStream(stderr.toByteArray(StandardCharsets.UTF_8))
        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = outStream
        override fun getErrorStream(): InputStream = errStream
        override fun waitFor(): Int = exitCode
        override fun exitValue(): Int = exitCode
        override fun destroy() {}
    }
}
