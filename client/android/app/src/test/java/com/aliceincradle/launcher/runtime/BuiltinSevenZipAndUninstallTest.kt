package com.aliceincradle.launcher.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.ComponentLayerRole
import com.aliceincradle.launcher.capability.StoragePathProvider as CapabilityStoragePathProvider
import com.aliceincradle.launcher.data.CatalogCategory
import com.aliceincradle.launcher.data.CatalogHttpClient
import com.aliceincradle.launcher.data.DownloadCatalogItem
import com.aliceincradle.launcher.data.DownloadContentStatus
import com.aliceincradle.launcher.data.DownloadQueueManager
import com.aliceincradle.launcher.data.RemoteCatalogFetcher
import com.aliceincradle.launcher.ui.MainViewModel
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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

    @Test
    fun aicpUnifiedBundleAndRuntimeDepUninstallStaysUninstalledAfterCatalogRefresh() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val storage = CapabilityStoragePathProvider(ctx)
        val dlDir = DownloadQueueManager.resolveDownloadDirectory(ctx)
        // Clean sandbox state before test
        listOf(
            File(storage.roomsRoot, "aicp"),
            File(File(storage.modsDir, "aicp"), "aicp"),
            File(File(File(storage.filesRoot, CapabilityStoragePathProvider.MODS_DIR), "aicp"), "aicp"),
            storage.installedDir("aicp"),
            storage.bionicWineDir,
            storage.depsWineDir,
            storage.box64Dir,
            storage.dxvkDir,
            storage.dacLayerDir
        ).forEach { if (it.exists()) it.deleteRecursively() }

        val box64Bytes = "test-wowbox64-dll".toByteArray()
        val box64Sha = sha256Of(box64Bytes)
        val layoutJson = """
            {
              "schemaVersion": 1,
              "componentId": "aicp",
              "displayName": "AICP Box64 + Wine",
              "version": "v0.1.0i",
              "buildNumber": "18",
              "translator": "box64",
              "hashPolicy": {
                "verifyOnLaunch": true,
                "requireLayoutFile": true,
                "onMismatch": "block_and_prompt_reinstall"
              },
              "components": [
                {
                  "id": "box64",
                  "displayName": "Box64",
                  "version": "hangover-11.16",
                  "targetSubdir": "box64",
                  "expectedFileHashes": {
                    "wowbox64.dll": "$box64Sha"
                  }
                }
              ]
            }
        """.trimIndent()

        val bundleFileName = "aicp-bundle-v0.1.0i-arm64.zip"
        val bundleArchive = File(dlDir, bundleFileName)
        ZipOutputStream(FileOutputStream(bundleArchive)).use { zos ->
            zos.putNextEntry(ZipEntry("layout.json"))
            zos.write(layoutJson.toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("deps/bionic_wine/bin/wine"))
            zos.write("#!/bin/sh\n".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("deps/box64/wowbox64.dll"))
            zos.write(box64Bytes)
            zos.closeEntry()
        }
        val duplicateArchive = File(File(storage.filesRoot, "downloads").apply { mkdirs() }, bundleFileName)
        if (duplicateArchive.canonicalPath != bundleArchive.canonicalPath) {
            bundleArchive.copyTo(duplicateArchive, overwrite = true)
        }
        val bundleSha = PostInstallVerifier.computeSha256Hex(bundleArchive)

        val catalogJson = """
            {
              "schemaVersion": 2,
              "updatedAt": "2026-12-04T00:00:00Z",
              "items": [
                {
                  "id": "aicp",
                  "name": "AICP 兼容运行时组件包",
                  "version": "v0.1.0i",
                  "category": "AICP",
                  "channel": "STABLE",
                  "sourceType": "GITHUB",
                  "originType": "ORIGINAL",
                  "sourceUrl": "https://example.invalid/aicp",
                  "downloadUrl": "https://example.invalid/$bundleFileName",
                  "author": "hazure",
                  "license": "MIT",
                  "releaseDate": "2026-12-04",
                  "sizeBytes": ${bundleArchive.length()},
                  "sha256": "$bundleSha",
                  "fileName": "$bundleFileName",
                  "componentRole": "${ComponentLayerRole.NON_VISUAL_ENGINE.wireKey}",
                  "providesLayoutGeneration": true
                },
                {
                  "id": "aicp-bionic-wine",
                  "name": "Bionic Wine",
                  "version": "11.0",
                  "category": "AICP",
                  "channel": "STABLE",
                  "sourceType": "GITHUB",
                  "originType": "ORIGINAL",
                  "sourceUrl": "https://example.invalid/wine",
                  "downloadUrl": "https://example.invalid/wine-bionic-arm64.tar.gz",
                  "author": "hazure",
                  "license": "LGPL",
                  "releaseDate": "2026-12-04",
                  "sizeBytes": 64,
                  "fileName": "wine-bionic-arm64.tar.gz"
                }
              ]
            }
        """.trimIndent()

        val catalogCache = tempFolder.newFile("catalog_aicp_uninstall.json")
        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            catalogFetcher = RemoteCatalogFetcher(
                httpClient = CatalogHttpClient { catalogJson },
                cacheFileProvider = { catalogCache }
            ),
            autoFetchCatalog = false
        )
        vm.attachContext(ctx)
        vm.refreshDownloadCatalog()

        val downloadedAicp = vm.uiState.value.downloadPage.allItems.first { it.id == "aicp" }
        assertEquals(DownloadContentStatus.DOWNLOADED, downloadedAicp.status)

        // Install unified AICP package -> populates rooms/aicp, Mods/aicp/aicp, and deps/*
        val installRes = vm.installOrRouteItemWithStorage(downloadedAicp, storage, ctx)
        assertTrue("Expected install success: ${installRes.exceptionOrNull()?.message}", installRes.isSuccess)
        assertTrue(File(storage.roomsRoot, "aicp/layout.json").isFile)
        assertTrue(File(File(storage.modsDir, "aicp"), "aicp/layout.json").isFile)
        assertTrue(File(storage.bionicWineDir, "bin/wine").isFile)
        assertTrue(File(storage.box64Dir, "wowbox64.dll").isFile)

        val installedAicp = vm.uiState.value.downloadPage.allItems.first { it.id == "aicp" }
        assertTrue(installedAicp.isInstalled)
        assertNotNull(installedAicp.installedPath)

        // Thorough delete (uninstall + deleteArchive=true)
        val uninstallRes = vm.uninstallItemWithStorage(
            item = installedAicp,
            deleteArchive = true,
            storageProvider = storage,
            context = ctx,
            downloadDir = dlDir
        )
        assertTrue("Expected uninstall success: ${uninstallRes.exceptionOrNull()?.message}", uninstallRes.isSuccess)
        assertFalse("rooms/aicp must be removed", File(storage.roomsRoot, "aicp").exists())
        assertFalse("Mods/aicp/aicp must be removed", File(File(storage.modsDir, "aicp"), "aicp").exists())
        assertFalse("deps/bionic_wine must be removed", storage.bionicWineDir.exists())
        assertFalse("deps/box64 must be removed", storage.box64Dir.exists())
        assertFalse("primary archive must be removed", bundleArchive.exists())
        assertFalse("duplicate archive must be removed", duplicateArchive.exists())

        // Refresh catalog and home status -> card MUST stay uninstalled (AVAILABLE) and not resurrect!
        vm.refreshDownloadCatalog()
        vm.refreshHomeStatus(notifyOnIssues = false)

        val afterRefreshAicp = vm.uiState.value.downloadPage.allItems.first { it.id == "aicp" }
        assertFalse("aicp must NOT show installed after refresh", afterRefreshAicp.isInstalled)
        assertNull(afterRefreshAicp.installedPath)
        assertNull(afterRefreshAicp.localFilePath)
        assertEquals(DownloadContentStatus.AVAILABLE, afterRefreshAicp.status)
        assertFalse("rooms/aicp must NOT be re-created on refresh", File(storage.roomsRoot, "aicp").exists())

        // Also verify standalone aicp-bionic-wine cleans BOTH deps/bionic_wine and fallback deps/wine
        File(storage.bionicWineDir, "bin").mkdirs()
        File(storage.bionicWineDir, "bin/wine").writeText("#!/bin/sh\n")
        File(storage.depsWineDir, "bin").mkdirs()
        File(storage.depsWineDir, "bin/wine").writeText("#!/bin/sh\n")
        val wineArchive = File(dlDir, "wine-bionic-arm64.tar.gz").apply { writeBytes("wine-pkg".toByteArray()) }

        vm.refreshDownloadCatalog()
        val installedWine = vm.uiState.value.downloadPage.allItems.first { it.id == "aicp-bionic-wine" }
        assertTrue(installedWine.isInstalled)

        val wineUninstall = vm.uninstallItemWithStorage(
            item = installedWine,
            deleteArchive = true,
            storageProvider = storage,
            context = ctx,
            downloadDir = dlDir
        )
        assertTrue(wineUninstall.isSuccess)
        assertFalse(storage.bionicWineDir.exists())
        assertFalse(storage.depsWineDir.exists())
        assertFalse(wineArchive.exists())

        vm.refreshDownloadCatalog()
        val afterRefreshWine = vm.uiState.value.downloadPage.allItems.first { it.id == "aicp-bionic-wine" }
        assertFalse("aicp-bionic-wine must NOT show installed after refresh", afterRefreshWine.isInstalled)
        assertNull(afterRefreshWine.installedPath)
        assertEquals(DownloadContentStatus.AVAILABLE, afterRefreshWine.status)
    }

    private fun crc32Of(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

    private fun sha256Of(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
