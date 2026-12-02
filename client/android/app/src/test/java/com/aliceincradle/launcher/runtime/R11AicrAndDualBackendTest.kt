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

    @Test
    fun bionicBackendRunsProbeInjectsDacLayerEnvAndExposesDisplayDescriptor() = runBlocking {
        val root = Files.createTempDirectory("aicl-r13-bionic-wiring").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native").apply { mkdirs() }
            val gameDir = File(root, "game").apply { mkdirs() }
            val exe = File(gameDir, "stub.exe").apply { writeText("MZ") }
            val fakeAicr = File(nativeDir, "libaicr.so").apply {
                writeText("bin")
                setExecutable(true, false)
            }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )
            File(paths.bionicWineDir, "bin").mkdirs()
            File(paths.bionicWineDir, "bin/wine").writeText("bionic-wine")
            paths.dacLayerDir.mkdirs()

            var capturedLaunchEnv: Map<String, String> = emptyMap()
            var capturedLaunchCmd: List<String> = emptyList()
            val client = AicrClient(
                pathProvider = paths,
                binaryProvider = { fakeAicr },
                ioDispatcher = Dispatchers.Unconfined,
                envProcessFactory = { cmd, _, extraEnv ->
                    val sub = cmd.getOrNull(1).orEmpty()
                    if (sub == "launch") {
                        capturedLaunchCmd = cmd
                        capturedLaunchEnv = extraEnv
                        val out = """{"schemaVersion":1,"command":"launch","event":"display","success":true,"data":{"transport":"ahb-dac","displaySocketPath":"${paths.dacSocketDir.absolutePath}/override-disp.sock"},"timestamp":"2026-12-02T00:00:00Z"}""" + "\n" +
                            """{"schemaVersion":1,"command":"launch","event":"result","success":true,"data":{"exitCode":0},"timestamp":"2026-12-02T00:00:01Z"}""" + "\n"
                        fakeProcess(stdout = out, stderr = "", exitCode = 0)
                    } else {
                        val out = """{"schemaVersion":1,"command":"probe","event":"result","success":true,"data":{"driverKind":"bionic-turnip","hasKgsl":true,"icdPath":"/icd/turnip.json","reason":"Adreno KGSL"},"timestamp":"2026-12-02T00:00:00Z"}""" + "\n"
                        fakeProcess(stdout = out, stderr = "", exitCode = 0)
                    }
                }
            )

            val backend = BionicAicrGameRuntimeBackend(
                pathProvider = paths,
                aicrClient = client,
                ioDispatcher = Dispatchers.Unconfined
            )
            val descriptors = mutableListOf<RuntimeDisplayDescriptor>()
            val logs = mutableListOf<String>()
            val res = backend.launch(
                RuntimeLaunchRequest(
                    gameRootDir = gameDir,
                    executableFile = exe,
                    onLog = { logs += it },
                    onDisplayStateChanged = { descriptors += it }
                )
            )
            assertTrue(res.success)
            assertTrue("launch must pass --config", capturedLaunchCmd.contains("--config"))
            val configFiles = paths.dacSocketDir.listFiles { f -> f.name.endsWith("-config.json") }?.toList().orEmpty()
            assertEquals(1, configFiles.size)
            assertTrue(capturedLaunchCmd.contains(configFiles.first().absolutePath))
            val configJson = org.json.JSONObject(configFiles.first().readText())
            assertTrue(configJson.getString("sessionId").startsWith("bionic-"))
            assertEquals("ahb-dac", configJson.getString("displayBackend"))
            assertEquals(paths.dacLayerDir.absolutePath, configJson.getString("dacLayerDir"))
            assertTrue(configJson.getBoolean("fullscreen"))
            assertTrue(paths.dacDisplaySocketFile("bionic-12345678").name.startsWith("d_"))
            assertTrue(paths.dacInputSocketFile("bionic-12345678").name.startsWith("i_"))
            assertEquals("ahb-dac", capturedLaunchEnv["AICL_DISPLAY_BACKEND"])
            assertEquals("1", capturedLaunchEnv["AICL_DAC_ENABLE"])
            assertEquals("VK_LAYER_AICL_DAC", capturedLaunchEnv["VK_INSTANCE_LAYERS"])
            assertEquals(paths.dacLayerDir.absolutePath, capturedLaunchEnv["VK_LAYER_PATH"])
            assertTrue(logs.any { it.contains("driver=bionic-turnip") })
            assertTrue(logs.any { it.contains("显示事件就绪") })
            assertTrue(descriptors.any { it.transport == RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC && !it.displaySocketPath.isNullOrBlank() })
            assertFalse(descriptors.last().isActive)

            // Verify AicrClient.launch --config overload
            var capturedConfigCmd: List<String> = emptyList()
            val configClient = AicrClient(
                pathProvider = paths,
                binaryProvider = { fakeAicr },
                ioDispatcher = Dispatchers.Unconfined,
                processFactory = { cmd, _ ->
                    capturedConfigCmd = cmd
                    fakeProcess(
                        stdout = """{"schemaVersion":1,"command":"launch","event":"result","success":true,"data":{"exitCode":0},"timestamp":"2026-12-02T00:00:00Z"}""" + "\n",
                        stderr = "",
                        exitCode = 0
                    )
                }
            )
            val cfgLaunchRes = configClient.launch(
                sessionId = "s-cfg",
                displaySocketPath = "",
                inputSocketPath = "",
                fullscreen = true,
                runtimeDir = paths.bionicWineDir,
                prefixDir = paths.winePrefixDir,
                gameRootDir = gameDir,
                executableFile = exe,
                configFile = configFiles.first()
            )
            assertTrue(cfgLaunchRes.isSuccess)
            assertTrue(capturedConfigCmd.contains("--config"))
            assertTrue(capturedConfigCmd.contains(configFiles.first().absolutePath))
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
