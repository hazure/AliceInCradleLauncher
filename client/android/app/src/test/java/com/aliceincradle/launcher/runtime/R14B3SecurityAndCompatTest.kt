package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.DependencyAssetSpec
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.data.DownloadProgressListener
import com.aliceincradle.launcher.data.DownloadQueueManager
import com.aliceincradle.launcher.data.DownloadRequest
import com.aliceincradle.launcher.data.EnvVarValidationResult
import com.aliceincradle.launcher.data.SettingsManager
import com.aliceincradle.launcher.ui.MainViewModel
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class R14B3SecurityAndCompatTest {

    @Test
    fun cleanStaleX11LockFilesDeletesDanglingSymlink() {
        val root = Files.createTempDirectory("aicl-b3-x11lock").toFile()
        try {
            val x11Tmp = File(root, "x11_tmp").apply { mkdirs() }
            val lockLink = File(x11Tmp, ".X0-lock").toPath()
            Files.createSymbolicLink(lockLink, File(root, "nonexistent_target").toPath())
            assertTrue(Files.isSymbolicLink(lockLink))
            assertFalse(lockLink.toFile().exists())

            val paths = StoragePathProvider({ File(root, "files") }, { File(root, "cache") })
            val backend = FexWineGameRuntimeBackend(paths)
            val logs = mutableListOf<String>()
            backend.cleanStaleX11LockFiles(x11Tmp) { logs += it }

            assertFalse("Dangling .X0-lock symlink must be deleted", Files.isSymbolicLink(lockLink))
            assertTrue(logs.any { it.contains(".X0-lock") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun wineRuntimeExtractorParsesGnuTarBase256Field() {
        val buf = ByteArray(12)
        // GNU base-256 encoding for 0x0000010000 = 65536
        buf[0] = 0x80.toByte()
        buf[9] = 0x01
        buf[10] = 0x00
        buf[11] = 0x00
        val parsed = WineRuntimeExtractor.parseOctal(buf, 0, 12)
        assertEquals(65536L, parsed)
    }

    @Test
    fun catalogRoutingNormalizesDotSlashPrefixForRemap() {
        val entries = listOf(
            ExtractedEntryExpectation("./GameRoot/AliceInCradle.exe", 100L),
            ExtractedEntryExpectation("./GameRoot/Data/level0", 200L)
        )
        val remapped = CatalogExtractorRegistry.remapEntriesAfterStrip(entries, "GameRoot")
        assertEquals("AliceInCradle.exe", remapped[0].relativePath)
        assertEquals("Data/level0", remapped[1].relativePath)
    }

    @Test
    fun downloadQueueCancelsQueuedItemAndClosesPreOpenedStream() {
        val root = Files.createTempDirectory("aicl-b3-queue").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val blocker = CountDownLatch(1)
            val startedFirst = CountDownLatch(1)
            val cancelledSecond = CountDownLatch(1)
            val secondStreamClosed = AtomicBoolean(false)

            val manager = DownloadQueueManager(
                scope = scope,
                workerCount = 1,
                streamDownloader = { req, listener ->
                    if (req.itemId == "item1") {
                        startedFirst.countDown()
                        blocker.await(5, TimeUnit.SECONDS)
                        listener.onCompleted(req.itemId, req.destFile)
                    } else {
                        fail("Cancelled queued item2 must not execute")
                    }
                }
            )
            manager.setListener(object : DownloadProgressListener {
                override fun onStarted(itemId: String) = Unit
                override fun onProgress(itemId: String, downloadedBytes: Long, totalBytes: Long, percent: Int) = Unit
                override fun onCompleted(itemId: String, file: File) = Unit
                override fun onFailed(itemId: String, errorMessage: String) = Unit
                override fun onCancelled(itemId: String) {
                    if (itemId == "item2") cancelledSecond.countDown()
                }
            })

            manager.enqueue(DownloadRequest("item1", "https://example.invalid/1", File(root, "1.bin")))
            assertTrue(startedFirst.await(3, TimeUnit.SECONDS))

            val trackedStream = object : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
                override fun close() {
                    secondStreamClosed.set(true)
                    super.close()
                }
            }
            manager.enqueue(
                DownloadRequest(
                    itemId = "item2",
                    url = "https://example.invalid/2",
                    destFile = File(root, "2.bin"),
                    preOpenedStream = trackedStream
                )
            )
            manager.cancel("item2")
            assertTrue("Queued preOpenedStream must be closed immediately on cancel", secondStreamClosed.get())

            blocker.countDown()
            assertTrue(cancelledSecond.await(3, TimeUnit.SECONDS))
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun sanitizeDownloadFileNameBlocksTraversalAndRuntimeDownloaderEnforcesHttps() = runBlocking {
        assertEquals("passwd", MainViewModel.sanitizeDownloadFileName("../../etc/passwd", "fallback.bin"))
        assertEquals("mod.zip", MainViewModel.sanitizeDownloadFileName("..\\sub\\mod.zip", "fallback.bin"))

        val root = Files.createTempDirectory("aicl-b3-https").toFile()
        try {
            val downloader = RuntimeAssetDownloader(
                transport = object : AssetHttpTransport {
                    override fun open(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpStreamResponse {
                        return HttpStreamResponse(302, 0L, redirectLocation = "http://insecure.example/payload.bin")
                    }
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val httpSpec = DependencyAssetSpec("a", "A", "1.0", "a.bin", "http://insecure.example/a.bin")
            try {
                downloader.download(httpSpec, File(root, "a.bin"))
                fail("Expected HTTP download to be rejected")
            } catch (ex: AssetDownloadException) {
                assertTrue(ex.message.orEmpty().contains("HTTPS"))
            }

            val redirectSpec = DependencyAssetSpec("b", "B", "1.0", "b.bin", "https://secure.example/b.bin")
            try {
                downloader.download(redirectSpec, File(root, "b.bin"))
                fail("Expected HTTPS -> HTTP downgrade redirect to be rejected")
            } catch (ex: AssetDownloadException) {
                assertTrue(ex.message.orEmpty().contains("HTTPS"))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun settingsManagerProtectsCriticalRuntimeAndDacEnvKeys() {
        val manager = SettingsManager(prefs = null)
        for (key in listOf("LD_PRELOAD", "LD_LIBRARY_PATH", "VK_ICD_FILENAMES", "AICL_DAC_SOCKET", "FEX_ROOTFS")) {
            assertTrue("Expected $key to be protected", manager.putEnvVar(key, "evil") is EnvVarValidationResult.Invalid)
        }
    }
}
