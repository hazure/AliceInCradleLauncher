package com.aliceincradle.launcher.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.StoragePathProvider as CapabilityStoragePathProvider
import com.aliceincradle.launcher.data.CatalogCategory
import com.aliceincradle.launcher.data.CatalogHttpClient
import com.aliceincradle.launcher.data.DownloadCatalogItem
import com.aliceincradle.launcher.data.DownloadContentStatus
import com.aliceincradle.launcher.data.RemoteCatalogFetcher
import com.aliceincradle.launcher.ui.MainViewModel
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.CRC32
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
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
class BuiltinSevenZipAndUninstallTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun registryResolvesBuiltinSevenZipByExtensionAndMagicOverCliFallback() {
        val registered = ArchiveExtractorRegistry.listRegistered()
        assertTrue(registered.any { it.id == "extractor.seven_z" && it.supportedExtensions.contains("7z") })
        assertTrue(registered.any { it.id == "extractor.zip_builtin" && it.supportedExtensions.contains("zip") })

        val byExt = ArchiveExtractorRegistry.resolveForFile(File("AliceInCradle_ver030i.7z"))
        assertNotNull(byExt)
        assertEquals("extractor.seven_z", byExt?.id)
        assertTrue(byExt?.isAvailable() == true)
        assertTrue(byExt?.displayName?.contains("BCJ2/LZMA2") == true)

        // Sniff 7z magic signature even when filename uses a generic extension
        val magicPayload = tempFolder.newFile("payload.bin").apply {
            writeBytes(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C, 0x00, 0x04))
        }
        val byMagic = CatalogExtractorRegistry.resolveForFile(magicPayload)
        assertEquals("extractor.seven_z", byMagic?.id)

        // Register/unregister custom extractor dynamically
        val customId = "extractor.test_tar"
        val custom = object : ArchiveExtractor {
            override val id: String = customId
            override val displayName: String = "Test Custom"
            override val supportedExtensions: Set<String> = setOf("tar")
            override fun isAvailable(): Boolean = true
            override fun extractWithManifest(
                archiveFile: File,
                destDir: File,
                onProgress: (ExtractProgress) -> Unit
            ) = ExtractManifest()
        }
        ArchiveExtractorRegistry.register(custom)
        assertEquals(customId, ArchiveExtractorRegistry.resolveForFile(File("demo.tar"))?.id)
        ArchiveExtractorRegistry.unregister(customId)
        assertNull(ArchiveExtractorRegistry.resolveForFile(File("demo.tar")))
    }

    @Test
    fun sevenZSessionStreamsChunksStripsRootAndEnforcesSizeCrc32Sha256AndZipSlip() {
        assertEquals(64 * 1024, BuiltinSevenZipExtractor.STREAM_BUFFER_SIZE)
        val destDir = tempFolder.newFolder("games_staging")
        val largeData = ByteArray(150 * 1024) { idx -> (idx % 251).toByte() }
        val stubData = "MZ-stub-exe".toByteArray(Charsets.UTF_8)
        val total = (largeData.size + stubData.size).toLong()
        val percents = mutableListOf<Int>()

        val handler = BuiltinSevenZipExtractor.SevenZExtractSessionHandler(
            archiveName = "AliceInCradle Win ver030i.7z",
            destDir = destDir,
            initialTotalBytes = total,
            onProgress = { percents.add(it.percent) }
        )
        handler.onSetTotal(total)

        val entries = listOf(
            Triple("AliceInCradle_ver030i", true, ByteArray(0)),
            Triple("AliceInCradle_ver030i/stub.exe", false, stubData),
            Triple("AliceInCradle_ver030i\\AliceInCradle_Data\\data.bin", false, largeData)
        )
        var completed = 0L
        entries.forEach { (path, isFolder, bytes) ->
            val out = handler.openEntryStream(path, isFolder)
            if (!isFolder && out != null) {
                var offset = 0
                while (offset < bytes.size) {
                    val end = (offset + 32 * 1024).coerceAtMost(bytes.size)
                    val chunk = bytes.copyOfRange(offset, end)
                    val written = handler.writeChunk(chunk)
                    assertEquals(chunk.size, written)
                    completed += written
                    handler.onSetCompleted(completed)
                    offset = end
                }
            }
            handler.finishEntry(ok = true, statusName = "OK")
        }
        handler.closeCurrentStreamQuietly()

        assertEquals(2, handler.processedEntries)
        assertTrue(percents.isNotEmpty())
        assertTrue(percents.zipWithNext().all { (a, b) -> a <= b })
        assertTrue(percents.last() <= 99)

        val stripped = CatalogExtractorRegistry.stripSingleRootDirIfNeeded(destDir)
        assertEquals("AliceInCradle_ver030i", stripped)

        val rawExpectations = listOf(
            ExtractedEntryExpectation(
                relativePath = "AliceInCradle_ver030i/stub.exe",
                expectedSize = stubData.size.toLong(),
                expectedCrc32 = crc32Of(stubData),
                expectedSha256 = sha256Of(stubData)
            ),
            ExtractedEntryExpectation(
                relativePath = "AliceInCradle_ver030i/AliceInCradle_Data/data.bin",
                expectedSize = largeData.size.toLong(),
                expectedCrc32 = crc32Of(largeData),
                expectedSha256 = sha256Of(largeData)
            )
        )
        val manifest = ExtractManifest(
            strippedRootDir = stripped,
            entries = CatalogExtractorRegistry.remapEntriesAfterStrip(rawExpectations, stripped)
        )

        PostInstallVerifier.verifyInstalledDir(destDir, manifest)
        assertArrayEquals(stubData, File(destDir, "stub.exe").readBytes())
        assertArrayEquals(largeData, File(destDir, "AliceInCradle_Data/data.bin").readBytes())

        // Zip-Slip path traversal must be blocked inside session handler
        val evilHandler = BuiltinSevenZipExtractor.SevenZExtractSessionHandler(
            archiveName = "evil.7z",
            destDir = destDir,
            initialTotalBytes = 10L,
            onProgress = {}
        )
        var zipSlipBlocked = false
        try {
            evilHandler.openEntryStream("..\\..\\outside.exe", isFolder = false)
        } catch (_: IOException) {
            zipSlipBlocked = true
        } finally {
            evilHandler.closeCurrentStreamQuietly()
        }
        assertTrue(zipSlipBlocked)

        // 1-byte tamper fails CRC32 post-install verification even when file size matches
        val dataFile = File(destDir, "AliceInCradle_Data/data.bin")
        val tampered = dataFile.readBytes().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
        dataFile.writeBytes(tampered)
        var crcFailed = false
        try {
            PostInstallVerifier.verifyInstalledDir(destDir, manifest)
        } catch (e: InstallVerificationException) {
            crcFailed = e.message?.contains("CRC32") == true
        }
        assertTrue(crcFailed)
    }

    @Test
    fun catalogInstallRouterStreamsSevenZToExternalGamesDirAndRollsBackOnVerificationFailure() {
        val extDir = tempFolder.newFolder("ext")
        val filesDir = tempFolder.newFolder("files")
        val cacheDir = tempFolder.newFolder("cache")
        val storage = CapabilityStoragePathProvider(
            filesDirProvider = { filesDir },
            cacheDirProvider = { cacheDir },
            externalFilesDirProvider = { extDir }
        )

        val stubBytes = "stub-win-binary".toByteArray(Charsets.UTF_8)
        val sevenZMagicArchive = tempFolder.newFile("AliceInCradle_ver030i.7z").apply {
            writeBytes(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C, 0x00, 0x04))
        }
        val testExtractorId = "extractor.seven_z_test_override"
        val testExtractor = object : PluggableArchiveExtractor {
            override val id: String = testExtractorId
            override val displayName: String = "Test High-Priority 7z Extractor"
            override val supportedExtensions: Set<String> = setOf("7z")
            override val priority: Int = 500
            override fun isAvailable(): Boolean = true
            override fun extractWithManifest(
                archiveFile: File,
                destDir: File,
                onProgress: (ExtractProgress) -> Unit
            ): ExtractManifest {
                destDir.mkdirs()
                val wrapper = File(destDir, "AliceInCradle_ver030i").apply { mkdirs() }
                File(wrapper, "stub.exe").writeBytes(stubBytes)
                val stripped = CatalogExtractorRegistry.stripSingleRootDirIfNeeded(destDir)
                onProgress(ExtractProgress(1, 100L, 100L))
                return ExtractManifest(
                    strippedRootDir = stripped,
                    entries = listOf(
                        ExtractedEntryExpectation(
                            relativePath = "stub.exe",
                            expectedSize = stubBytes.size.toLong(),
                            expectedCrc32 = crc32Of(stubBytes),
                            expectedSha256 = sha256Of(stubBytes)
                        )
                    )
                )
            }
        }

        CatalogExtractorRegistry.register(testExtractor)
        try {
            val item = DownloadCatalogItem(
                id = "aic-win-030i",
                title = "AliceInCradle 0.30i",
                tags = listOf("0.30i"),
                sizeLabel = "1 KB",
                status = DownloadContentStatus.DOWNLOADED,
                version = "0.30i",
                categoryEnum = CatalogCategory.VANILLA_GAME,
                localFilePath = sevenZMagicArchive.absolutePath,
                sha256 = PostInstallVerifier.computeSha256Hex(sevenZMagicArchive)
            )
            val targetDir = CatalogInstallRouter.installItemPayload(item, sevenZMagicArchive, storage)
            assertEquals(
                File(File(extDir, "Games"), "0.30i-AliceInCradle").canonicalPath,
                targetDir.canonicalPath
            )
            assertTrue(File(targetDir, "stub.exe").isFile)
            assertFalse(File(targetDir, "AliceInCradle_ver030i").exists())
        } finally {
            CatalogExtractorRegistry.unregister(testExtractorId)
        }

        // Real BuiltinSevenZipExtractor error on invalid 7z stream cleans staging + leaves no empty install dir
        val failedDir = File(File(extDir, "Games"), "0.99-bad-AliceInCradle")
        var failed = false
        try {
            CatalogInstallRouter.installItemPayload(
                item = DownloadCatalogItem(
                    id = "aic-bad-7z",
                    title = "Corrupt 7z",
                    tags = emptyList(),
                    sizeLabel = "8 B",
                    status = DownloadContentStatus.DOWNLOADED,
                    version = "0.99-bad",
                    categoryEnum = CatalogCategory.VANILLA_GAME,
                    localFilePath = sevenZMagicArchive.absolutePath
                ),
                payloadFile = sevenZMagicArchive,
                storageProvider = storage
            )
        } catch (_: IOException) {
            failed = true
        }
        assertTrue(failed)
        assertFalse(failedDir.exists())
    }

    @Test
    fun safeUninstallValidatesSandboxBoundariesClearsActiveStateAndRefreshesCardStates() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val extDir = tempFolder.newFolder("ext")
        val filesDir = tempFolder.newFolder("files")
        val cacheDir = tempFolder.newFolder("cache")
        val dlDir = File(extDir, "Download").apply { mkdirs() }
        val storage = CapabilityStoragePathProvider(
            filesDirProvider = { filesDir },
            cacheDirProvider = { cacheDir },
            externalFilesDirProvider = { extDir }
        )
        val outsideDir = tempFolder.newFolder("outside_sandbox").apply {
            File(this, "keep.txt").writeText("untouched")
        }

        val gameDirA = File(storage.gamesDir, "0.30i-AliceInCradle").apply {
            mkdirs()
            File(this, "stub.exe").writeText("stub-a")
        }
        val archiveA = File(dlDir, "AliceInCradle_ver030i.7z").apply {
            writeBytes("archive-a".toByteArray())
        }
        GameInstallScanner.saveActiveInstance(
            ctx,
            InstalledGameInstance(
                itemId = "aic-win-latest",
                title = "AliceInCradle 0.30i",
                installDirPath = gameDirA.absolutePath,
                executableRelativePath = "stub.exe",
                installedAtMs = 1L
            )
        )

        val v2Json = """
            {
              "schemaVersion": 2,
              "updatedAt": "2026-06-01T00:00:00Z",
              "items": [
                {
                  "id": "aic-win-latest",
                  "name": "AliceInCradle 0.30i",
                  "version": "0.30i",
                  "category": "VANILLA_GAME",
                  "channel": "STABLE",
                  "sourceType": "OFFICIAL_WEB",
                  "originType": "ORIGINAL",
                  "sourceUrl": "https://example.invalid/aic",
                  "author": "Nanamoel",
                  "license": "Commercial",
                  "releaseDate": "2026-06-01",
                  "sizeBytes": 1024,
                  "fileName": "AliceInCradle_ver030i.7z"
                }
              ]
            }
        """.trimIndent()
        val catalogFile = tempFolder.newFile("catalog_uninstall.json")
        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            catalogFetcher = RemoteCatalogFetcher(
                httpClient = CatalogHttpClient { v2Json },
                cacheFileProvider = { catalogFile }
            ),
            autoFetchCatalog = false
        )
        vm.refreshDownloadCatalog()
        assertEquals(1, vm.uiState.value.downloadPage.allItems.size)

        // Security check 1: reject deleting root directory (gamesDir)
        val illegalRootItem = vm.uiState.value.downloadPage.allItems.first().copy(
            status = DownloadContentStatus.DOWNLOADED,
            localFilePath = archiveA.absolutePath,
            isInstalled = true,
            installedPath = storage.gamesDir.absolutePath
        )
        val rootBlocked = vm.uninstallItemWithStorage(
            item = illegalRootItem,
            deleteArchive = true,
            storageProvider = storage,
            context = ctx,
            downloadDir = dlDir
        )
        assertTrue(rootBlocked.isFailure)
        assertTrue(rootBlocked.exceptionOrNull() is SecurityException)
        assertTrue(gameDirA.isDirectory)
        assertTrue(archiveA.isFile)

        // Security check 2: reject deleting directory outside sandbox
        val outsideBlocked = vm.uninstallItemWithStorage(
            item = illegalRootItem.copy(installedPath = outsideDir.absolutePath),
            deleteArchive = false,
            storageProvider = storage,
            context = ctx,
            downloadDir = dlDir
        )
        assertTrue(outsideBlocked.isFailure)
        assertTrue(outsideBlocked.exceptionOrNull() is SecurityException)
        assertTrue(File(outsideDir, "keep.txt").isFile)

        // Mode 1: uninstall game directory ONLY -> keep archive, card reverts to DOWNLOADED ("安装/查看")
        val installedItemA = illegalRootItem.copy(installedPath = gameDirA.absolutePath)
        vm.requestUninstall(installedItemA)
        assertTrue(vm.uiState.value.downloadPage.uninstallDialog.isDialogOpen)
        assertFalse(vm.uiState.value.downloadPage.uninstallDialog.deleteArchive)

        val dirOnlyRes = vm.uninstallItemWithStorage(
            item = installedItemA,
            deleteArchive = false,
            storageProvider = storage,
            context = ctx,
            downloadDir = dlDir
        )
        assertTrue(dirOnlyRes.isSuccess)
        assertFalse(gameDirA.exists())
        assertTrue("Archive should remain when deleteArchive=false", archiveA.isFile)
        assertNull(GameInstallScanner.loadActiveInstance(ctx))
        assertFalse(vm.uiState.value.downloadPage.uninstallDialog.isDialogOpen)

        val afterDirOnly = vm.uiState.value.downloadPage.items.first()
        assertFalse(afterDirOnly.isInstalled)
        assertNull(afterDirOnly.installedPath)
        assertEquals(DownloadContentStatus.DOWNLOADED, afterDirOnly.status)
        assertEquals(archiveA.canonicalPath, File(afterDirOnly.localFilePath!!).canonicalPath)

        // Mode 2: uninstall directory AND delete archive -> card reverts to AVAILABLE ("下载")
        gameDirA.mkdirs()
        File(gameDirA, "stub.exe").writeText("stub-a-reinstalled")
        GameInstallScanner.saveActiveInstance(
            ctx,
            InstalledGameInstance(
                itemId = "aic-win-latest",
                title = "AliceInCradle 0.30i",
                installDirPath = gameDirA.absolutePath,
                executableRelativePath = "stub.exe",
                installedAtMs = 2L
            )
        )
        val reinstalled = afterDirOnly.copy(
            isInstalled = true,
            installedPath = gameDirA.absolutePath
        )
        vm.requestUninstall(reinstalled)
        vm.updateUninstallDeleteArchive(true)
        assertTrue(vm.uiState.value.downloadPage.uninstallDialog.deleteArchive)

        val withArchiveRes = vm.uninstallItemWithStorage(
            item = reinstalled,
            deleteArchive = true,
            storageProvider = storage,
            context = ctx,
            downloadDir = dlDir
        )
        assertTrue(withArchiveRes.isSuccess)
        assertFalse(gameDirA.exists())
        assertFalse("Archive must be deleted when deleteArchive=true", archiveA.exists())
        assertNull(GameInstallScanner.loadActiveInstance(ctx))

        val afterDeleteArchive = vm.uiState.value.downloadPage.items.first()
        assertFalse(afterDeleteArchive.isInstalled)
        assertNull(afterDeleteArchive.installedPath)
        assertNull(afterDeleteArchive.localFilePath)
        assertEquals(DownloadContentStatus.AVAILABLE, afterDeleteArchive.status)
        assertEquals(0, afterDeleteArchive.progressPercent)
        assertEquals(0L, afterDeleteArchive.downloadedBytes)
    }

    private fun crc32Of(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

    private fun sha256Of(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
