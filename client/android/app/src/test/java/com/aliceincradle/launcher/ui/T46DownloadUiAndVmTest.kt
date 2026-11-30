package com.aliceincradle.launcher.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.bridge.DownloadCoordinator
import com.aliceincradle.launcher.bridge.GameSourceResolver
import com.aliceincradle.launcher.bridge.ShortCodeCacheStore
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.data.CatalogCategory
import com.aliceincradle.launcher.data.CatalogHttpClient
import com.aliceincradle.launcher.data.CatalogOriginType
import com.aliceincradle.launcher.data.DownloadCatalogItem
import com.aliceincradle.launcher.data.DownloadContentStatus
import com.aliceincradle.launcher.data.DownloadQueueManager
import com.aliceincradle.launcher.data.DownloadRequest
import com.aliceincradle.launcher.data.RealFileSystemRepository
import com.aliceincradle.launcher.data.RemoteCatalogFetcher
import com.aliceincradle.launcher.runtime.PostInstallVerifier
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class T46DownloadUiAndVmTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun iconUrlResolverReturnsNullForMissingOrInvalidUrls() {
        assertNull(resolveCatalogItemIconUrl(null))
        assertNull(resolveCatalogItemIconUrl(""))
        assertNull(resolveCatalogItemIconUrl("   "))
        assertNull(resolveCatalogItemIconUrl("ftp://invalid.example/icon.png"))
        assertNull(resolveCatalogItemIconUrl("relative/icon.png"))
        assertEquals(
            "https://example.invalid/icon.png",
            resolveCatalogItemIconUrl("  https://example.invalid/icon.png ")
        )
    }

    @Test
    fun viewModelRoutesDirectGithubDownloadAndNetdiskPage() {
        val catalogFile = tempFolder.newFile("catalog_v2.json")
        val v2Json = """
            {
              "schemaVersion": 2,
              "updatedAt": "2026-06-01T00:00:00Z",
              "items": [
                {
                  "id": "gh-mod-1",
                  "name": "GitHub Direct Mod",
                  "version": "1.2.3",
                  "summary": "Direct HTTP stream from GitHub",
                  "category": "MOD",
                  "channel": "STABLE",
                  "sourceType": "GITHUB",
                  "originType": "ORIGINAL",
                  "downloadUrl": "https://github.com/example/better-ui/releases/download/v1.2.3/BetterUI.dll",
                  "sourceUrl": "https://github.com/example/better-ui",
                  "author": "AliceDev",
                  "license": "MIT",
                  "releaseDate": "2026-06-01",
                  "sizeBytes": 16,
                  "fileName": "BetterUI.dll"
                },
                {
                  "id": "pan-pack-1",
                  "name": "网盘整合包",
                  "version": "0.30i",
                  "summary": "Share page redirect",
                  "category": "MODPACK",
                  "channel": "BETA",
                  "sourceType": "NETDISK",
                  "originType": "REPOST",
                  "sourceUrl": "https://pan.example.invalid/s/demo",
                  "originalUrl": "https://original.example.invalid/modpack",
                  "repostNote": "搬运测试",
                  "author": "Porter",
                  "license": "CC-BY-4.0",
                  "releaseDate": "2026-05-15",
                  "sizeBytes": 1024
                }
              ]
            }
        """.trimIndent()

        val dir = tempFolder.newFolder("dl")
        val fetcher = RemoteCatalogFetcher(
            httpClient = CatalogHttpClient { v2Json },
            cacheFileProvider = { catalogFile }
        )
        var resolverCalled = false
        val resolver = GameSourceResolver(
            shortLinkRedirectFetcher = {
                resolverCalled = true
                Result.failure(IllegalStateException("should not be called for github direct"))
            }
        )
        val coordinator = DownloadCoordinator(
            resolver = resolver,
            shortCodeStore = ShortCodeCacheStore(tempFolder.newFile("sc.properties"))
        )
        val capturedRequests = mutableListOf<DownloadRequest>()
        val queueManager = DownloadQueueManager(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            ioDispatcher = Dispatchers.Unconfined,
            workerCount = 1,
            streamDownloader = { req, listener ->
                capturedRequests.add(req)
                req.destFile.parentFile?.mkdirs()
                req.destFile.writeText("mod-binary-bytes")
                listener.onProgress(req.itemId, 16L, 16L, 100)
                listener.onCompleted(req.itemId, req.destFile)
            }
        )
        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            fileRepository = RealFileSystemRepository(),
            catalogFetcher = fetcher,
            downloadQueueManagerOverride = queueManager,
            autoFetchCatalog = false,
            downloadCoordinatorOverride = coordinator
        )

        val parsed = fetcher.fetchCatalog(dir).getOrThrow()
        assertEquals(2, parsed.size)

        vm.refreshDownloadCatalog()
        assertEquals(2, vm.uiState.value.downloadPage.allItems.size)

        // Filter by category + origin
        vm.selectCategoryFilter(CatalogCategory.MOD)
        assertEquals(listOf("gh-mod-1"), vm.uiState.value.downloadPage.items.map { it.id })
        vm.selectCategoryFilter(null)
        vm.selectOriginTypeFilter(CatalogOriginType.REPOST)
        assertEquals(listOf("pan-pack-1"), vm.uiState.value.downloadPage.items.map { it.id })
        vm.selectOriginTypeFilter(null)

        // Trigger GitHub item -> goes DIRECT_HTTP via queueManager (requireArchiveMagic = false), no coordinator call
        vm.triggerCatalogDownload("gh-mod-1")
        assertEquals(1, capturedRequests.size)
        assertFalse(resolverCalled)
        assertFalse(capturedRequests[0].requireArchiveMagic)
        assertTrue(capturedRequests[0].url.endsWith("/BetterUI.dll"))

        // Trigger Netdisk share item -> emits pendingExternalUrl
        vm.triggerCatalogDownload("pan-pack-1")
        assertEquals("https://pan.example.invalid/s/demo", vm.acquisitionState.value.pendingExternalUrl)
        vm.consumePendingExternalUrl()
        assertNull(vm.acquisitionState.value.pendingExternalUrl)
    }

    @Test
    fun installOrRouteItemWithStorageVerifiesAndUpdatesUiState() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(ctx.packageName.isNotBlank())
        val extDir = tempFolder.newFolder("ext")
        val filesDir = tempFolder.newFolder("files")
        val cacheDir = tempFolder.newFolder("cache")
        val storage = StoragePathProvider(
            filesDirProvider = { filesDir },
            cacheDirProvider = { cacheDir },
            externalFilesDirProvider = { extDir }
        )

        val zipFile = tempFolder.newFile("AliceInCradle_ver030i.zip")
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            zos.putNextEntry(ZipEntry("AliceInCradle_ver030i/AliceInCradle.exe"))
            zos.write("exe-payload".toByteArray())
            zos.closeEntry()
        }
        val sha = PostInstallVerifier.computeSha256Hex(zipFile)

        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            autoFetchCatalog = false
        )
        val item = DownloadCatalogItem(
            id = "aic-win-latest",
            title = "AliceInCradle 0.30i",
            tags = listOf("0.30i"),
            sizeLabel = "1 KB",
            status = DownloadContentStatus.DOWNLOADED,
            version = "0.30i",
            categoryEnum = CatalogCategory.VANILLA_GAME,
            localFilePath = zipFile.absolutePath,
            sha256 = sha
        )

        val res = vm.installOrRouteItemWithStorage(item, storage, context = null)
        assertTrue(res.isSuccess)
        val target = res.getOrThrow()
        assertEquals(File(File(extDir, "Games"), "0.30i-AliceInCradle").canonicalPath, target.canonicalPath)
        assertEquals(MainViewModel.AcquisitionPhase.READY, vm.acquisitionState.value.phase)
        assertTrue(vm.acquisitionState.value.showCompletionDialog)
        assertTrue(vm.acquisitionState.value.statusMessage?.contains(target.absolutePath) == true)

        vm.dismissAcquisitionDialog()
        assertFalse(vm.acquisitionState.value.showCompletionDialog)

        // Checksum failure moves phase to EXTRACT_FAILED and cleans up directory
        val badRes = vm.installOrRouteItemWithStorage(
            item.copy(id = "bad-hash", version = "0.99y", sha256 = "f".repeat(64)),
            storage,
            context = null
        )
        assertTrue(badRes.isFailure)
        assertEquals(MainViewModel.AcquisitionPhase.EXTRACT_FAILED, vm.acquisitionState.value.phase)
        assertFalse(File(File(extDir, "Games"), "0.99y-AliceInCradle").exists())
    }
}
