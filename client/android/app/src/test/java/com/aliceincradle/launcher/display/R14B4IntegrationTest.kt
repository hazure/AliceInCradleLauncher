package com.aliceincradle.launcher.display

import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.runtime.AicrNdjsonEvent
import com.aliceincradle.launcher.runtime.AicrSessionConfig
import com.aliceincradle.launcher.runtime.RuntimeAutoProvisioner
import com.aliceincradle.launcher.runtime.RuntimeDisplayDescriptor
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/**
 * R14-B4B integration tests covering:
 * 1. Real `aicr` JSON schema contract (config serialization + NDJSON event parsing).
 * 2. Event-driven `frame_presented` wakeup & `AhbNativeSurfacePresenterImpl` fallback/routing.
 * 3. `RuntimeAutoProvisioner` StatFs space pre-check, `0755` permissions, atomic `.ready` marker,
 *    and packaged `libVkLayer_aicl_dac.so` discovery in `StoragePathProvider`.
 */
@RunWith(AndroidJUnit4::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class R14B4IntegrationTest {

    @Test
    fun `aicr session config and NDJSON display event match Go supervisor contract`() {
        val cfg = AicrSessionConfig(
            sessionId = "sess-r14-b4",
            displayBackend = RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC,
            dacLayerDir = "/data/user/0/app/files/deps/dac_layer",
            width = 1280,
            height = 720,
            displaySocketPath = "/data/user/0/app/cache/dac/d_r14b4.sock",
            inputSocketPath = "/data/user/0/app/cache/dac/i_r14b4.sock",
            fullscreen = true,
            wineRuntimeDir = "/data/user/0/app/files/deps/bionic_wine",
            winePrefixDir = "/data/user/0/app/files/runtime/wineprefix",
            gameRootDir = "/data/user/0/app/files/Games/0.31-AliceInCradle",
            executablePath = "/data/user/0/app/files/Games/0.31-AliceInCradle/AliceInCradle.exe",
            dxvkDir = "/data/user/0/app/files/deps/dxvk",
            fexRootfs = "/data/user/0/app/files/deps/fex",
            dxvkDlls = listOf("d3d11.dll", "dxgi.dll"),
            extraEnv = mapOf("AICL_DISPLAY_BACKEND" to "ahb_dac"),
            pidFilePath = "/data/user/0/app/cache/dac/sess-r14-b4.pid"
        )
        val obj = JSONObject(cfg.toJsonString())
        assertEquals("sess-r14-b4", obj.getString("sessionId"))
        assertEquals(RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC, obj.getString("displayBackend"))
        assertEquals("/data/user/0/app/cache/dac/d_r14b4.sock", obj.getString("displaySocketPath"))
        assertEquals("/data/user/0/app/cache/dac/i_r14b4.sock", obj.getString("inputSocketPath"))
        assertEquals("/data/user/0/app/files/deps/fex", obj.getString("fexRootfs"))
        assertEquals(2, obj.getJSONArray("dxvkDlls").length())
        assertEquals("ahb_dac", obj.getJSONObject("extraEnv").getString("AICL_DISPLAY_BACKEND"))

        val displayEventLine =
            """{"schemaVersion":1,"command":"launch","event":"display","success":true,"data":{"sessionId":"sess-r14-b4","transport":"ahb_dac","displaySocketPath":"/tmp/d.sock","inputSocketPath":"/tmp/i.sock","width":1280,"height":720},"timestamp":"2026-12-03T00:00:00Z"}"""
        val parsed = AicrNdjsonEvent.parseOrNull(displayEventLine)
        assertNotNull(parsed)
        assertEquals("launch", parsed!!.command)
        assertEquals("display", parsed.event)
        assertTrue(parsed.success)
        assertEquals("ahb_dac", parsed.data?.optString("transport"))
        assertEquals(1280, parsed.data?.optInt("width"))
    }

    @Test
    fun `dac display frame source notifies frame listener on SHM frame and frame_presented`() {
        val tempFile = Files.createTempFile("aicl_r14b4_frame_", ".raw").toFile()
        try {
            // 2x1 RGBA8888: pixel0=[0xAA,0xBB,0xCC,0xFF], pixel1=[0x11,0x22,0x33,0xFF]
            val rgbaBytes = byteArrayOf(
                0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xFF.toByte(),
                0x11.toByte(), 0x22.toByte(), 0x33.toByte(), 0xFF.toByte()
            )
            FileOutputStream(tempFile).use { it.write(rgbaBytes) }

            val wakeCount = AtomicInteger(0)
            val source = DacDisplayFrameSource(
                displaySocketPath = "/tmp/unused_r14b4.sock",
                sessionId = "s1",
                ahbPresenter = AhbNativeSurfacePresenterImpl(),
                autoConnect = false
            )
            source.setFrameAvailableListener { wakeCount.incrementAndGet() }

            RandomAccessFile(tempFile, "r").use { raf ->
                val msg = DacDisplayControlMessage(
                    type = DacDisplayControlMessage.TYPE_FRAME_PRESENTED,
                    sessionId = "s1",
                    width = 2,
                    height = 1,
                    format = "RGBA8888",
                    stride = 8,
                    hasFd = true
                )
                assertTrue(source.onFrameFd(raf.fd, msg))
            }
            assertEquals("SHM frame should trigger event-driven wakeup", 1, wakeCount.get())

            val pixels = IntArray(2)
            val info = source.readFrameArgb(pixels)
            assertNotNull(info)
            assertEquals(0xFFAABBCC.toInt(), pixels[0])
            assertEquals(0xFF112233.toInt(), pixels[1])

            source.handleControlMessage(
                DacDisplayControlMessage(
                    type = DacDisplayControlMessage.TYPE_FRAME_PRESENTED,
                    sessionId = "s1",
                    width = 2,
                    height = 1,
                    hasFd = false
                )
            )
            assertEquals("Control frame_presented should trigger wakeup", 2, wakeCount.get())
            source.close()
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `ahb presenter safely degrades when native bridge is unavailable or format is non-AHB`() {
        val bridgeCalled = AtomicBoolean(false)
        val fakeBridge = object : AhbNativeSurfacePresenterImpl.NativeAhbBridge {
            override fun isLoaded(): Boolean = false
            override fun presentFdToSurface(
                surface: Surface,
                fd: FileDescriptor,
                width: Int,
                height: Int,
                format: String
            ): Boolean {
                bridgeCalled.set(true)
                return true
            }
        }
        val presenter = AhbNativeSurfacePresenterImpl(nativeBridge = fakeBridge)
        val tempFile = Files.createTempFile("aicl_r14b4_ahb_", ".bin").toFile()
        try {
            RandomAccessFile(tempFile, "r").use { raf ->
                assertFalse(presenter.isNativeBridgeReady())
                assertFalse(presenter.presentAhbFd(raf.fd, 1280, 720, "RGBA8888"))
                assertFalse(presenter.presentAhbFd(raf.fd, 1280, 720, AhbNativeSurfacePresenterImpl.FORMAT_AHB))
                assertFalse(bridgeCalled.get())
            }
            presenter.close()
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `runtime auto provisioner enforces free space, 0755 permissions, atomic ready marker, and native dac discovery`() {
        val root = Files.createTempDirectory("aicl_r14b4_prov_").toFile()
        try {
            val overlayDir = File(root, "bionic_wine").apply { mkdirs() }
            val binDir = File(overlayDir, "bin").apply { mkdirs() }
            val wineBin = File(binDir, "wine64").apply {
                writeText("#!/bin/sh\n")
                setExecutable(false, false)
            }
            val dacLib = File(overlayDir, "libVkLayer_aicl_dac.so").apply {
                writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
                setExecutable(false, false)
            }

            try {
                RuntimeAutoProvisioner.requireAvailableSpace(
                    targetDir = overlayDir,
                    requiredBytes = 512L * 1024L * 1024L,
                    spaceProvider = { 64L * 1024L * 1024L }
                )
                fail("Expected IOException when available space is below required threshold")
            } catch (expected: IOException) {
                assertTrue(expected.message.orEmpty().contains("存储空间不足"))
            }

            val marker = RuntimeAutoProvisioner.finalizeOverlayProvisioning(
                targetDir = overlayDir,
                component = "bionic_wine",
                version = "9.22-bionic-arm64",
                requiredFreeBytes = 128L * 1024L * 1024L,
                spaceProvider = { 1024L * 1024L * 1024L }
            )
            assertTrue(marker.isFile)
            assertFalse(File(overlayDir, ".ready.tmp").exists())
            assertTrue(wineBin.canExecute())
            assertTrue(dacLib.canExecute())
            assertTrue(RuntimeAutoProvisioner.isReadyMarkerValid(overlayDir, "9.22-bionic-arm64"))
            assertFalse(RuntimeAutoProvisioner.isReadyMarkerValid(overlayDir, "other-version"))

            val nativeLibDir = File(root, "jniLibs").apply { mkdirs() }
            File(nativeLibDir, StoragePathProvider.VK_LAYER_DAC_NATIVE_LIB_NAME).writeBytes(byteArrayOf(1, 2, 3, 4))
            val pathProvider = StoragePathProvider(
                filesDirProvider = { File(root, "files").apply { mkdirs() } },
                cacheDirProvider = { File(root, "cache").apply { mkdirs() } },
                nativeLibraryDirProvider = { nativeLibDir }
            )
            assertNotNull(pathProvider.nativeDacLayerLibraryFile)
            assertTrue(pathProvider.hasValidDacLayer())
        } finally {
            root.deleteRecursively()
        }
    }
}
