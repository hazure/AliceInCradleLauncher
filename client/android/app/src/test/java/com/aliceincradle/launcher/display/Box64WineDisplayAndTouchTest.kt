package com.aliceincradle.launcher.display

import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.runtime.AicrSessionConfig
import com.aliceincradle.launcher.runtime.Box64WineRuntimeBackend
import com.aliceincradle.launcher.runtime.GameRuntimeBackendRegistry
import com.aliceincradle.launcher.runtime.RuntimeDisplayDescriptor
import com.aliceincradle.launcher.runtime.RuntimeLaunchRequest
import com.aliceincradle.launcher.ui.GameLaunchPhase
import com.aliceincradle.launcher.ui.MainViewModel
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class Box64WineDisplayAndTouchTest {

    @Test
    fun dacDisplaySourceDecodesRgbaAndBgraAndResetsOnResize() {
        val tmpDir = Files.createTempDirectory("aicl-dac-box64-display").toFile()
        try {
            val frameFile = File(tmpDir, "frame.bin")
            // 2 pixels: RGBA [0xFF, 0x11, 0x22, 0xFF] and [0x10, 0x20, 0x30, 0xFF]
            FileOutputStream(frameFile).use { fos ->
                fos.write(byteArrayOf(0xFF.toByte(), 0x11, 0x22, 0xFF.toByte(), 0x10, 0x20, 0x30, 0xFF.toByte()))
            }
            var closedCount = 0
            val source = DacDisplayFrameSource(
                displaySocketPath = "/tmp/d_box64.sock",
                sessionId = "s-box64",
                autoConnect = false,
                fdCloser = { closedCount++ }
            )
            source.use { src ->
                FileInputStream(frameFile).use { fis ->
                    val ok = src.onFrameFd(
                        fis.fd,
                        DacDisplayControlMessage(
                            type = DacDisplayControlMessage.TYPE_SHM_FRAME,
                            sessionId = "s-box64",
                            width = 2,
                            height = 1,
                            format = "RGBA8888",
                            stride = 8
                        )
                    )
                    assertTrue(ok)
                }
                val out = IntArray(2)
                val info = src.readFrameArgb(out)
                assertNotNull(info)
                assertEquals(0xFFFF1122.toInt(), out[0])
                assertEquals(0xFF102030.toInt(), out[1])

                src.handleControlMessage(
                    DacDisplayControlMessage(
                        type = DacDisplayControlMessage.TYPE_SURFACE_RESIZE,
                        width = 1280,
                        height = 720
                    )
                )
                assertNull(src.readFrameArgb(out))
            }
            assertEquals(0, closedCount)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun touchClientSanitizesNonFiniteCoordinatesAndNeverDropsDownUp() {
        val nanEvent = DacInputEvent(
            type = DacInputEvent.TYPE_TOUCH_DOWN,
            sessionId = "s-nan",
            pointerId = 0,
            normX = Float.NaN,
            normY = Float.POSITIVE_INFINITY,
            pressure = Float.NaN,
            timestampMs = 42L
        )
        val obj = JSONObject(nanEvent.toNdjsonLine())
        assertEquals(0.0, obj.getDouble("normX"), 0.0001)
        assertEquals(0.0, obj.getDouble("normY"), 0.0001)
        assertEquals(1.0, obj.getDouble("pressure"), 0.0001)

        val fakeClient = DacTouchInputClient(inputSocketPath = "")
        fakeClient.close()
        assertFalse(fakeClient.enqueue(nanEvent))
    }

    @Test
    fun displayFrameSourceFactorySupportsBothXvfbAndDacAndBox64BackendBuildsConfig() {
        val tmpDir = Files.createTempDirectory("aicl-box64-backend").toFile()
        try {
            val filesDir = File(tmpDir, "files").apply { mkdirs() }
            val cacheDir = File(tmpDir, "cache").apply { mkdirs() }
            val nativeDir = File(tmpDir, "native").apply { mkdirs() }
            val gameDir = File(tmpDir, "game").apply { mkdirs() }
            val exeFile = File(gameDir, "stub.exe").apply { writeText("MZ") }

            val fakeAicr = File(nativeDir, "libaicr.so").apply {
                writeText("#!/bin/sh\n")
                setExecutable(true, false)
            }
            assertTrue(fakeAicr.canExecute())

            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )
            val wineDir = File(paths.bionicWineDir, "bin").apply { mkdirs() }
            File(wineDir, "wine").apply {
                writeText("#!/bin/sh\n")
                setExecutable(true, false)
            }
            paths.box64Dir.mkdirs()

            val backend = Box64WineRuntimeBackend(paths)
            assertTrue(backend.isAvailable())
            assertEquals(Box64WineRuntimeBackend.BACKEND_ID, backend.backendId)

            val cfg = backend.buildSessionConfig(
                RuntimeLaunchRequest(
                    gameRootDir = gameDir,
                    executableFile = exeFile,
                    envOverrides = mapOf("BOX64_LOG" to "1")
                ),
                sessionId = "s_box64_test"
            )
            assertEquals(AicrSessionConfig.TRANSLATOR_BOX64, cfg.translator)
            assertEquals(paths.box64Dir.absolutePath, cfg.box64Dir)
            assertEquals("1", cfg.extraEnv["BOX64_LOG"])
            assertEquals("1", cfg.extraEnv["BOX64_DYNAREC"])
            assertEquals("1", cfg.extraEnv["BOX64_NOBANNER"])
            val parsedCfg = JSONObject(cfg.toJsonString())
            assertEquals("box64", parsedCfg.getString("translator"))
            assertEquals(paths.box64Dir.absolutePath, parsedCfg.getString("box64Dir"))

            val xvfbFile = File(tmpDir, "Xvfb_screen0")
            val xvfbSrc = DisplayFrameSourceFactory.create(
                RuntimeDisplayDescriptor(
                    kind = RuntimeDisplayDescriptor.KIND_XVFB_FBDIR,
                    framebufferFile = xvfbFile,
                    isActive = true
                )
            )
            assertNotNull(xvfbSrc)
            assertEquals("xvfb_fbdir", xvfbSrc!!.sourceId)
            xvfbSrc.close()

            val dacSrc = DisplayFrameSourceFactory.createFromPath(
                displayKind = RuntimeDisplayDescriptor.KIND_BIONIC_DAC,
                framebufferPath = null,
                isActive = true,
                displaySocketPath = paths.dacDisplaySocketFile("s_box64_test").absolutePath,
                sessionId = "s_box64_test"
            )
            assertNotNull(dacSrc)
            assertEquals("ahb_dac", dacSrc!!.sourceId)
            dacSrc.close()

            GameRuntimeBackendRegistry.register(backend)
            assertEquals(Box64WineRuntimeBackend.BACKEND_ID, GameRuntimeBackendRegistry.resolveBestBackend()?.backendId)
            GameRuntimeBackendRegistry.unregister(Box64WineRuntimeBackend.BACKEND_ID)

            val vm = MainViewModel(ioDispatcher = Dispatchers.Unconfined, autoFetchCatalog = false)
            vm.openRuntimeConsole()
            assertTrue(vm.uiState.value.gameRuntime.isConsoleOpen)
            vm.toggleRuntimeLogPanel()
            assertFalse(vm.uiState.value.gameRuntime.isLogPanelExpanded)
            vm.dismissRuntimeConsole()
            assertFalse(vm.uiState.value.gameRuntime.isConsoleOpen)
            assertEquals(GameLaunchPhase.IDLE, vm.uiState.value.gameRuntime.phase)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
