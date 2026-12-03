package com.aliceincradle.launcher.display

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.runtime.BionicAicrGameRuntimeBackend
import com.aliceincradle.launcher.runtime.EnvironmentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileDescriptor
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class WaylandShmAndExtraLibsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extraLibsManifestCoversFreeTypeAndDynamicAssetListing() {
        assertTrue(StoragePathProvider.BIONIC_EXTRA_LIB_FILES.contains("libbz2.so.1.0"))
        assertTrue(StoragePathProvider.BIONIC_EXTRA_LIB_FILES.contains("libxml2.so.16"))
        assertTrue(StoragePathProvider.BIONIC_EXTRA_LIB_FILES.contains("libz.so.1"))

        val filesRoot = tempFolder.newFolder("files")
        val cacheRoot = tempFolder.newFolder("cache")
        val fakeAssets = mapOf(
            "bionic_extra_libs/libbz2.so.1.0" to byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 1),
            "bionic_extra_libs/libxml2.so.16" to byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 2),
            "bionic_extra_libs/libz.so.1" to byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 3),
            "bionic_extra_libs/libcustom.so.9" to byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 4)
        )
        val provider = StoragePathProvider(
            filesDirProvider = { filesRoot },
            cacheDirProvider = { cacheRoot },
            assetOpener = { path -> fakeAssets[path]?.let(::ByteArrayInputStream) },
            assetLister = { dir ->
                if (dir == StoragePathProvider.BIONIC_EXTRA_LIBS_ASSET_DIR) {
                    listOf("libbz2.so.1.0", "libxml2.so.16", "libz.so.1", "libcustom.so.9")
                } else {
                    emptyList()
                }
            }
        )
        val backend = BionicAicrGameRuntimeBackend(provider)
        val logs = mutableListOf<String>()
        val extractedDir = backend.ensureBionicExtraLibsExtracted { logs += it }
        assertNotNull(extractedDir)
        for (name in listOf("libbz2.so.1.0", "libxml2.so.16", "libz.so.1", "libcustom.so.9")) {
            val f = File(extractedDir, name)
            assertTrue("Expected extracted extra lib $name", f.isFile && f.length() == 5L)
        }
        assertTrue(logs.any { it.contains("extracted=4") && it.contains("total=4") })

        // Second call should skip all 4 already-extracted files.
        logs.clear()
        backend.ensureBionicExtraLibsExtracted { logs += it }
        assertTrue(logs.any { it.contains("extracted=0") && it.contains("skipped=4") })
    }

    @Test
    fun dacDisplayFrameSourceDecodesWaylandShmWithOffsetAndArbitratesAhbPriority() {
        var nowMs = 1_000L
        var ahbPresented = 0
        val presenter = object : AhbNativeSurfacePresenter {
            override fun presentAhbFd(fd: FileDescriptor, width: Int, height: Int, format: String): Boolean {
                ahbPresented++
                return true
            }
        }
        val source = DacDisplayFrameSource(
            displaySocketPath = "/tmp/unused.sock",
            sessionId = "sess-shm-arb",
            ahbPresenter = presenter,
            autoConnect = false,
            clockMs = { nowMs },
            fdCloser = { /* no-op in JVM test; RandomAccessFile manages underlying FD */ }
        )

        val shmFile = tempFolder.newFile("wl_shm_frame.bin")
        // 4-byte offset + 2x1 pixels in Wayland little-endian [B, G, R, X]
        // pixel 0: B=0x11, G=0x22, R=0x33 -> 0xFF332211
        // pixel 1: B=0xAA, G=0xBB, R=0xCC -> 0xFFCCBBAA
        shmFile.writeBytes(
            byteArrayOf(
                0x00, 0x00, 0x00, 0x00,
                0x11, 0x22, 0x33, 0x00,
                0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xFF.toByte()
            )
        )

        val shmMsg = DacDisplayControlMessage.parseOrNull(
            """{"type":"shm_frame","sessionId":"sess-shm-arb","width":2,"height":1,"stride":8,"offset":4,"format":"XRGB8888","hasFd":true}"""
        )
        assertNotNull(shmMsg)
        assertEquals(4, shmMsg!!.offset)
        assertEquals(DacDisplayControlMessage.TYPE_SHM_FRAME, shmMsg.type)

        // 1. Before any AHB frame, wl_shm frame is decoded and available.
        RandomAccessFile(shmFile, "r").use { raf ->
            assertTrue(source.onFrameFd(raf.fd, shmMsg))
        }
        val outPixels = IntArray(2)
        val info = source.readFrameArgb(outPixels)
        assertNotNull(info)
        assertEquals(2, info!!.width)
        assertEquals(1, info.height)
        assertEquals(0xFF332211.toInt(), outPixels[0])
        assertEquals(0xFFCCBBAA.toInt(), outPixels[1])

        // 2. Vulkan AHB hardware frame arrives at t=1000ms -> takes priority and clears SW snapshot.
        val ahbMsg = DacDisplayControlMessage(
            type = DacDisplayControlMessage.TYPE_FRAME_PRESENTED,
            sessionId = "sess-shm-arb",
            width = 1280,
            height = 720,
            format = "RGBA8888",
            hasFd = true
        )
        assertTrue(source.onFrameFd(FileDescriptor(), ahbMsg))
        assertEquals(1, ahbPresented)
        assertNull(source.readFrameArgb(outPixels))

        // 3. wl_shm frame arrives at t=1200ms (within 500ms AHB priority window) -> ignored.
        nowMs = 1_200L
        RandomAccessFile(shmFile, "r").use { raf ->
            assertFalse(source.onFrameFd(raf.fd, shmMsg))
        }
        assertNull(source.readFrameArgb(outPixels))

        // 4. wl_shm frame arrives at t=1500ms (>= 500ms after last AHB frame) -> accepted again.
        nowMs = 1_500L
        RandomAccessFile(shmFile, "r").use { raf ->
            assertTrue(source.onFrameFd(raf.fd, shmMsg))
        }
        val resumedInfo = source.readFrameArgb(outPixels)
        assertNotNull(resumedInfo)
        assertEquals(0xFF332211.toInt(), outPixels[0])
        assertEquals(0xFFCCBBAA.toInt(), outPixels[1])
    }

    @Test
    fun resetBionicWinePrefixOnlyPreservesDepsAndGameDirs() = runBlocking {
        val filesRoot = tempFolder.newFolder("reset_files")
        val cacheRoot = tempFolder.newFolder("reset_cache")
        val provider = StoragePathProvider(
            filesDirProvider = { filesRoot },
            cacheDirProvider = { cacheRoot }
        )
        val bionicPrefix = provider.bionicWinePrefixDir
        val regFile = File(bionicPrefix, "system.reg").apply { writeText("WINE REGISTRY") }
        val depsMarker = File(provider.bionicWineDir, ".ready").apply {
            parentFile?.mkdirs()
            writeText("v19")
        }
        val gameExe = File(provider.gamesDir, "AliceInCradle.exe").apply { writeText("MZ") }

        val res = EnvironmentManager.resetBionicWinePrefixOnly(provider, Dispatchers.IO)
        assertTrue(res.success)
        assertFalse("Expected wineprefix_bionic to be deleted", regFile.exists())
        assertTrue("Expected deps/bionic_wine/.ready to be preserved", depsMarker.isFile)
        assertTrue("Expected game exe to be preserved", gameExe.isFile)
    }
}
