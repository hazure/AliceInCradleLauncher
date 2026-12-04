package com.aliceincradle.launcher.ui

import com.aliceincradle.launcher.data.CatalogHttpClient
import com.aliceincradle.launcher.data.DownloadContentStatus
import com.aliceincradle.launcher.data.DownloadQueueManager
import com.aliceincradle.launcher.data.RemoteCatalogFetcher
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MainViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun downloadPageFetchesCatalogFiltersAndRunsChannelQueue() {
        val sampleItems = listOf(
            com.aliceincradle.launcher.data.DownloadCatalogItem(
                id = "aic-core-0.30",
                title = "Alice In Cradle 0.30",
                tags = listOf("游戏本体", "稳定版"),
                sizeLabel = "1.0 KB",
                sizeBytes = 1024L,
                status = DownloadContentStatus.AVAILABLE,
                appName = "AIC",
                versionChannel = "稳定版",
                category = "游戏本体",
                isCompatibleVersion = true,
                isFeatured = true,
                author = "hazure",
                downloadUrl = "https://example.com/aic.zip",
                fileName = "aic.zip"
            ),
            com.aliceincradle.launcher.data.DownloadCatalogItem(
                id = "mod-legacy-relic",
                title = "Legacy Relic Pack",
                tags = listOf("武器强化", "旧版"),
                sizeLabel = "512 B",
                sizeBytes = 512L,
                status = DownloadContentStatus.DISABLED,
                appName = "AIC",
                versionChannel = "稳定版",
                category = "武器强化",
                isCompatibleVersion = false,
                isFeatured = false,
                author = "ArchiveTeam",
                downloadUrl = ""
            )
        )
        val fetcher = object : RemoteCatalogFetcher(CatalogHttpClient { "[]" }) {
            override fun fetchCatalog(downloadDir: File?) = Result.success(sampleItems)
        }
        val queueScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val queue = DownloadQueueManager(
            scope = queueScope,
            ioDispatcher = Dispatchers.Unconfined,
            workerCount = 1,
            streamDownloader = { req, listener ->
                req.destFile.parentFile?.mkdirs()
                req.destFile.writeText("downloaded-payload")
                listener.onProgress(req.itemId, 18L, 18L, 100)
                listener.onCompleted(req.itemId, req.destFile)
            }
        )
        val shortCodeFile = tempFolder.newFile("aicl_shortlink_cache.properties")
        val shortCodeStore = com.aliceincradle.launcher.bridge.ShortCodeCacheStore(shortCodeFile).apply {
            save(
                com.aliceincradle.launcher.bridge.CachedShortCode(
                    shortCode = "Oz4hM",
                    fileName = "aic.zip",
                    version = null,
                    isManual = false
                )
            )
        }
        val resolver = com.aliceincradle.launcher.bridge.GameSourceResolver(
            shortLinkRedirectFetcher = { Result.success("https://dl.aliceincradle.dev/vanilla/aic.zip?x-oss-signature=sig1") }
        )
        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            catalogFetcher = fetcher,
            downloadQueueManagerOverride = queue,
            autoFetchCatalog = true,
            gameSourceResolverOverride = resolver,
            shortCodeStoreOverride = shortCodeStore,
            useWebViewPrimaryOverride = false
        )

        val initialPage = vm.uiState.value.downloadPage
        assertEquals(2, initialPage.allItems.size)
        assertTrue(initialPage.statsText.contains("共 2 个内容"))

        vm.updateDownloadQuery("Legacy Relic")
        assertEquals(1, vm.uiState.value.downloadPage.items.size)
        assertEquals("mod-legacy-relic", vm.uiState.value.downloadPage.items.first().id)

        vm.updateDownloadQuery("")
        vm.triggerCatalogDownload("aic-core-0.30")
        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline) {
            val cur = vm.uiState.value.downloadPage.allItems.first { it.id == "aic-core-0.30" }
            if (cur.status == DownloadContentStatus.DOWNLOADED) break
            Thread.sleep(20)
        }
        val downloaded = vm.uiState.value.downloadPage.allItems.first { it.id == "aic-core-0.30" }
        assertEquals(DownloadContentStatus.DOWNLOADED, downloaded.status)
        assertEquals(100, downloaded.progressPercent)
        assertEquals(0, vm.uiState.value.downloadPage.activeDownloadCount)
    }

    @Test
    fun remoteCatalogFailureShowsClearRetryPromptWithoutCrashing() {
        val failingFetcher = object : RemoteCatalogFetcher(CatalogHttpClient { throw java.io.IOException("HTTP 404") }) {
            override fun fetchCatalog(downloadDir: File?) =
                Result.failure<List<com.aliceincradle.launcher.data.DownloadCatalogItem>>(
                    java.io.IOException("索引获取失败，请检查网络或稍后重试")
                )
        }
        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            catalogFetcher = failingFetcher,
            autoFetchCatalog = true
        )
        assertEquals("索引获取失败，请检查网络或稍后重试", vm.uiState.value.downloadPage.catalogError)
        assertTrue(vm.uiState.value.downloadPage.items.isEmpty())
    }
}
