package com.aliceincradle.launcher.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.runtime.CatalogExtractorRegistry
import com.aliceincradle.launcher.runtime.CatalogInstallRouter
import com.aliceincradle.launcher.runtime.CatalogSourceRouter
import com.aliceincradle.launcher.runtime.InstallTargetKind
import com.aliceincradle.launcher.runtime.PostInstallVerifier
import com.aliceincradle.launcher.runtime.SourceDownloadStrategy
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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
class T46CatalogV2Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseV2CatalogPopulatesAllFieldsAndHandlesNullsAndUnknownEnums() {
        val json = """
            {
              "schemaVersion": 2,
              "updatedAt": "2026-06-01T00:00:00Z",
              "unknownTopLevel": { "nested": 123 },
              "items": [
                {
                  "id": "aic-win-latest",
                  "name": "AliceInCradle 官方正式版",
                  "version": "0.30i",
                  "summary": "官方原版 Windows 安装包",
                  "category": "VANILLA_GAME",
                  "channel": "STABLE",
                  "sourceType": "OFFICIAL_WEB",
                  "originType": "ORIGINAL",
                  "sourceUrl": "https://aliceincradle.example.invalid/release",
                  "originalUrl": null,
                  "repostNote": null,
                  "author": "Nanamoel",
                  "license": "Commercial",
                  "releaseDate": "2026-05-01T12:00:00Z",
                  "sizeBytes": 1073741824,
                  "sha256": null,
                  "iconUrl": "https://example.invalid/icon.png",
                  "tags": ["official", "vanilla"],
                  "compatibleGameVersions": ["0.30i"],
                  "extraFutureField": "should_ignore"
                },
                {
                  "id": "future-mod",
                  "name": "Future Shader Pack",
                  "version": "2.1.0",
                  "summary": "Shader enhancer",
                  "category": "SHADER_PACK_FUTURE",
                  "channel": "CANARY_FUTURE",
                  "sourceType": "IPFS_FUTURE",
                  "originType": "FORK_FUTURE",
                  "sourceUrl": "https://github.com/example/shader",
                  "downloadUrl": "https://github.com/example/shader/releases/download/v2.1/shader.zip",
                  "author": "AliceDev",
                  "license": "MIT",
                  "releaseDate": "2026-05-20",
                  "sizeBytes": 2048,
                  "sha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                }
              ]
            }
        """.trimIndent()

        val items = RemoteCatalogFetcher().parseCatalogJson(json, null)
        assertEquals(2, items.size)

        val official = items[0]
        assertEquals("aic-win-latest", official.id)
        assertEquals("AliceInCradle 官方正式版", official.title)
        assertEquals("0.30i", official.version)
        assertEquals(CatalogCategory.VANILLA_GAME, official.categoryEnum)
        assertEquals(CatalogChannel.STABLE, official.channelEnum)
        assertEquals(CatalogSourceType.OFFICIAL_WEB, official.sourceTypeEnum)
        assertEquals(CatalogOriginType.ORIGINAL, official.originTypeEnum)
        assertNull("JSON null must not become literal string 'null'", official.originalUrl)
        assertNull("JSON null sha256 must map to null", official.sha256)
        assertEquals("https://example.invalid/icon.png", official.iconUrl)
        assertEquals("Commercial", official.license)
        assertEquals("2026-05-01T12:00:00Z", official.releaseDate)
        assertEquals(listOf("0.30i"), official.compatibleGameVersions)

        val future = items[1]
        assertEquals(CatalogCategory.UNKNOWN, future.categoryEnum)
        assertEquals("SHADER_PACK_FUTURE", future.rawCategory)
        assertEquals(CatalogChannel.UNKNOWN, future.channelEnum)
        assertEquals("CANARY_FUTURE", future.rawChannel)
        assertEquals(CatalogSourceType.UNKNOWN, future.sourceTypeEnum)
        assertEquals("IPFS_FUTURE", future.rawSourceType)
        assertEquals(CatalogOriginType.UNKNOWN, future.originTypeEnum)
        assertEquals("FORK_FUTURE", future.rawOriginType)
        assertEquals("SHADER_PACK_FUTURE", future.categoryEnum.displayLabel(future.rawCategory))
    }

    @Test
    fun parseV1LegacySchemaRemainsBackwardCompatible() {
        val v1Json = """
            {
              "resources": [
                {
                  "id": "legacy-mod-1",
                  "title": "经典武器增强",
                  "version": "1.2",
                  "versionChannel": "稳定版",
                  "stability": "Beta",
                  "category": "武器强化",
                  "author": "LegacyAuthor",
                  "description": "兼容旧版字段",
                  "downloadUrl": "https://mirror.example.invalid/legacy-mod.zip",
                  "fileName": "legacy-mod.zip",
                  "sizeBytes": 4096,
                  "expectedSha256": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                  "tags": ["0.30i"]
                },
                {
                  "id": "legacy-vanilla",
                  "title": "AliceInCradle 本体",
                  "category": "游戏本体",
                  "channel": "稳定版",
                  "fileName": "AliceInCradle_ver030i.7z"
                }
              ]
            }
        """.trimIndent()

        val parsed = RemoteCatalogFetcher().parseCatalogJson(v1Json, null)
        assertEquals(2, parsed.size)

        val mod = parsed[0]
        assertEquals(CatalogCategory.MOD, mod.categoryEnum)
        assertEquals(CatalogChannel.STABLE, mod.channelEnum)
        assertEquals(CatalogSourceType.MIRROR_WEB, mod.sourceTypeEnum)
        assertEquals("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", mod.sha256)
        assertNull(mod.iconUrl)

        val game = parsed[1]
        assertEquals(CatalogCategory.VANILLA_GAME, game.categoryEnum)
        assertEquals(CatalogSourceType.OFFICIAL_WEB, game.sourceTypeEnum)
    }

    @Test
    fun filterAndSearchWorkAcrossMultiDimensionsAndMetadata() {
        val items = listOf(
            DownloadCatalogItem(
                id = "aic-win-latest",
                title = "AliceInCradle 官方原版",
                tags = listOf("official"),
                sizeLabel = "1.0 GB",
                status = DownloadContentStatus.AVAILABLE,
                version = "0.30i",
                author = "Nanamoel",
                license = "Commercial",
                categoryEnum = CatalogCategory.VANILLA_GAME,
                channelEnum = CatalogChannel.STABLE,
                sourceTypeEnum = CatalogSourceType.OFFICIAL_WEB,
                originTypeEnum = CatalogOriginType.ORIGINAL
            ),
            DownloadCatalogItem(
                id = "bep-mod-repost",
                title = "Fast Load Mod",
                tags = listOf("qol"),
                sizeLabel = "256 KB",
                status = DownloadContentStatus.AVAILABLE,
                version = "0.9.1",
                author = "ModderK",
                license = "MIT",
                categoryEnum = CatalogCategory.MOD,
                channelEnum = CatalogChannel.BETA,
                sourceTypeEnum = CatalogSourceType.GITHUB,
                originTypeEnum = CatalogOriginType.REPOST
            )
        )

        val byAuthor = DownloadCatalogFilter.filterItems(items, DownloadFilterState(query = "modderk"))
        assertEquals(listOf("bep-mod-repost"), byAuthor.map { it.id })

        val byLicense = DownloadCatalogFilter.filterItems(items, DownloadFilterState(query = "MIT"))
        assertEquals(listOf("bep-mod-repost"), byLicense.map { it.id })

        val byVersion = DownloadCatalogFilter.filterItems(items, DownloadFilterState(query = "0.30i"))
        assertEquals(listOf("aic-win-latest"), byVersion.map { it.id })

        val byDims = DownloadCatalogFilter.filterItems(
            items,
            DownloadFilterState(
                selectedCategoryEnum = CatalogCategory.MOD,
                selectedChannelEnum = CatalogChannel.BETA,
                selectedSourceTypeEnum = CatalogSourceType.GITHUB,
                selectedOriginTypeEnum = CatalogOriginType.REPOST
            )
        )
        assertEquals(listOf("bep-mod-repost"), byDims.map { it.id })
    }

    @Test
    fun sourceRouterDecidesExpectedDownloadStrategies() {
        val official = DownloadCatalogItem(
            id = "o1",
            title = "Official",
            tags = emptyList(),
            sizeLabel = "1 GB",
            status = DownloadContentStatus.AVAILABLE,
            sourceTypeEnum = CatalogSourceType.OFFICIAL_WEB,
            downloadUrl = "https://should-be-ignored-for-official.example.invalid/game.7z",
            sourceUrl = "https://aliceincradle.dev"
        )
        assertEquals(SourceDownloadStrategy.IN_APP_CAPTURE, CatalogSourceRouter.decide(official).strategy)

        val github = official.copy(
            id = "g1",
            sourceTypeEnum = CatalogSourceType.GITHUB,
            downloadUrl = "https://github.com/a/b/releases/download/v1/mod.zip"
        )
        val ghDecision = CatalogSourceRouter.decide(github)
        assertEquals(SourceDownloadStrategy.DIRECT_HTTP, ghDecision.strategy)
        assertEquals("https://github.com/a/b/releases/download/v1/mod.zip", ghDecision.targetUrl)

        val gitee = official.copy(
            id = "ge1",
            sourceTypeEnum = CatalogSourceType.GITEE,
            downloadUrl = "https://gitee.com/a/b/releases/download/v1/mod.dll"
        )
        assertEquals(SourceDownloadStrategy.DIRECT_HTTP, CatalogSourceRouter.decide(gitee).strategy)

        val netdiskShare = official.copy(
            id = "n1",
            sourceTypeEnum = CatalogSourceType.NETDISK,
            downloadUrl = "",
            sourceUrl = "https://pan.baidu.com/s/1xxxx"
        )
        assertEquals(SourceDownloadStrategy.EXTERNAL_NETDISK_PAGE, CatalogSourceRouter.decide(netdiskShare).strategy)

        val netdiskDirect = official.copy(
            id = "n2",
            sourceTypeEnum = CatalogSourceType.NETDISK,
            downloadUrl = "https://cdn.pan.example.invalid/files/pack.7z?token=abc"
        )
        assertEquals(SourceDownloadStrategy.DIRECT_HTTP, CatalogSourceRouter.decide(netdiskDirect).strategy)
    }

    @Test
    fun installRouterRoutesGameModsAndComponentsAndEnforcesChecksum() {
        val filesDir = tempFolder.newFolder("internal_files")
        val cacheDir = tempFolder.newFolder("cache")
        val extDir = tempFolder.newFolder("ext_files")
        val storage = StoragePathProvider(
            filesDirProvider = { filesDir },
            cacheDirProvider = { cacheDir },
            externalFilesDirProvider = { extDir }
        )

        // 1) VANILLA_GAME zip with redundant single wrapper folder -> stripped to Games/0.30i-AliceInCradle
        val gameZip = createZipArchive(
            tempFolder.newFile("AliceInCradle_ver030i.zip"),
            mapOf("AliceInCradle_ver030i/AliceInCradle.exe" to "MZ-stub-exe".toByteArray())
        )
        val gameSha = PostInstallVerifier.computeSha256Hex(gameZip)
        val gameItem = DownloadCatalogItem(
            id = "aic-win-latest",
            title = "AliceInCradle",
            tags = listOf("0.30i"),
            sizeLabel = "1 KB",
            status = DownloadContentStatus.DOWNLOADED,
            version = "0.30i",
            categoryEnum = CatalogCategory.VANILLA_GAME,
            sha256 = gameSha
        )
        val gameTarget = CatalogInstallRouter.installItemPayload(gameItem, gameZip, storage)
        assertEquals(File(File(extDir, "Games"), "0.30i-AliceInCradle").canonicalPath, gameTarget.canonicalPath)
        assertTrue(File(gameTarget, "AliceInCradle.exe").isFile)

        // 2) MOD payload (.dll) -> Mods/mod/<id> without overwriting Games/
        val modFile = tempFolder.newFile("BetterUI.dll").apply { writeText("dll-bytes") }
        val modItem = DownloadCatalogItem(
            id = "better-ui",
            title = "Better UI",
            tags = emptyList(),
            sizeLabel = "9 B",
            status = DownloadContentStatus.DOWNLOADED,
            categoryEnum = CatalogCategory.MOD,
            sha256 = PostInstallVerifier.computeSha256Hex(modFile)
        )
        val modPlan = CatalogInstallRouter.resolvePlan(modItem, storage, modFile)
        assertEquals(InstallTargetKind.MODS_DIR, modPlan.kind)
        val modTarget = CatalogInstallRouter.installItemPayload(modItem, modFile, storage)
        assertTrue(modTarget.canonicalPath.startsWith(File(extDir, "Mods").canonicalPath))
        assertTrue(File(modTarget, "BetterUI.dll").isFile)

        // 3) PYTHON payload -> internal files/components/python/<id>-<ver>
        val pyZip = createZipArchive(
            tempFolder.newFile("python-311.zip"),
            mapOf("python.exe" to "py-bin".toByteArray())
        )
        val pyItem = DownloadCatalogItem(
            id = "python-runtime",
            title = "Python 3.11",
            tags = emptyList(),
            sizeLabel = "6 B",
            status = DownloadContentStatus.DOWNLOADED,
            version = "3.11.9",
            categoryEnum = CatalogCategory.PYTHON,
            sha256 = PostInstallVerifier.computeSha256Hex(pyZip)
        )
        val pyPlan = CatalogInstallRouter.resolvePlan(pyItem, storage, pyZip)
        assertEquals(InstallTargetKind.COMPONENTS_DIR, pyPlan.kind)
        val pyTarget = CatalogInstallRouter.installItemPayload(pyItem, pyZip, storage)
        assertTrue(pyTarget.canonicalPath.startsWith(File(filesDir, "components").canonicalPath))
        assertTrue(File(pyTarget, "python.exe").isFile)
        // Games dir remains intact
        assertTrue(File(gameTarget, "AliceInCradle.exe").isFile)

        // 4) Corrupted SHA-256 must fail and leave no partial directory
        val badItem = gameItem.copy(id = "bad-sha", version = "0.99z", sha256 = "0".repeat(64))
        val badExpectedDir = File(File(extDir, "Games"), "0.99z-AliceInCradle")
        var caught = false
        try {
            CatalogInstallRouter.installItemPayload(badItem, gameZip, storage)
        } catch (_: Exception) {
            caught = true
        }
        assertTrue("Checksum mismatch must throw", caught)
        assertFalse("Failed install target must be cleaned up", badExpectedDir.exists())
    }

    @Test
    fun verifyMagicAllowsNonArchiveWhenFlagDisabledAndStillBlocksHtml() {
        val dllPart = tempFolder.newFile("mod.dll.part").apply { writeBytes("MZ-binary".toByteArray()) }
        val dllDest = File(tempFolder.root, "mod.dll")
        val okResult = DownloadQueueManager.verifyMagicAndFinalize(
            partFile = dllPart,
            destFile = dllDest,
            expectedSha256 = PostInstallVerifier.computeSha256Hex(dllPart),
            fp = "fp1",
            requireArchiveMagic = false
        )
        assertTrue(okResult.isSuccess)
        assertTrue(dllDest.isFile)

        val cfPart = tempFolder.newFile("cf.part").apply {
            writeBytes("<html><title>Just a moment...</title>cloudflare</html>".toByteArray(StandardCharsets.UTF_8))
        }
        val cfDest = File(tempFolder.root, "cf.dll")
        val cfResult = DownloadQueueManager.verifyMagicAndFinalize(
            partFile = cfPart,
            destFile = cfDest,
            expectedSha256 = null,
            fp = "fp2",
            requireArchiveMagic = false
        )
        assertTrue("CF challenge page must still fail even when requireArchiveMagic=false", cfResult.isFailure)
    }

    @Test
    fun zipSlipAttackIsBlockedDuringExtraction() {
        val destDir = tempFolder.newFolder("extract_safe")
        val maliciousZip = tempFolder.newFile("evil.zip")
        ZipOutputStream(FileOutputStream(maliciousZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../../outside.txt"))
            zos.write("pwn".toByteArray())
            zos.closeEntry()
        }
        val extractor = CatalogExtractorRegistry.resolveForFile(maliciousZip)!!
        var blocked = false
        try {
            extractor.extractWithManifest(maliciousZip, destDir)
        } catch (e: Exception) {
            blocked = e.message?.contains("Zip-Slip") == true
        }
        assertTrue("Zip-Slip traversal must be blocked", blocked)
    }

    @Test
    fun parseCatalogParsesConcreteAicpComponentsAndBlocksLatestAndBadTarZipSlip() {
        val sampleSha = "a".repeat(64)
        val jsonWithAicp = """
            {
              "schemaVersion": 2,
              "items": [
                {
                  "id": "aic-win-latest",
                  "name": "Alice In Cradle",
                  "version": "0.30i",
                  "category": "VANILLA_GAME",
                  "channel": "STABLE",
                  "sourceType": "OFFICIAL_WEB"
                },
                {
                  "id": "aicp-bad-latest",
                  "name": "Bad Latest AICP",
                  "version": "latest",
                  "category": "AICP",
                  "channel": "STABLE",
                  "sourceType": "GITHUB",
                  "downloadUrl": "https://example.invalid/bad.zip",
                  "sha256": "$sampleSha"
                }
              ],
              "components": [
                {
                  "id": "aicp",
                  "version": "v0.1.0g",
                  "name": "AICP 核心兼容引擎",
                  "category": "AICP",
                  "componentRole": "non_visual_engine",
                  "requiredDependencies": ["aicp-bionic-wine@the412-v19-proton-11.0-3", "aicp-box64@hangover-11.16"],
                  "downloadUrl": "https://github.com/hazure/AICP/releases/download/wine-bionic-arm64-the412-v19-r14/libaicr.so",
                  "sha256": "$sampleSha",
                  "sizeBytes": 2490520,
                  "enabled": true
                },
                {
                  "id": "aicp-comp-latest",
                  "version": "latest",
                  "name": "Should Be Skipped",
                  "downloadUrl": "https://github.com/hazure/AICP/releases/download/tag/bad.tar.gz",
                  "sha256": "$sampleSha",
                  "enabled": true
                }
              ]
            }
        """.trimIndent()

        val items = RemoteCatalogFetcher().parseCatalogJson(jsonWithAicp, null)
        assertEquals(listOf("aic-win-latest", "aicp-bad-latest", "aicp"), items.map { it.id })
        val badItem = items[1]
        assertEquals(DownloadContentStatus.DISABLED, badItem.status)
        assertFalse(badItem.isCompatibleVersion)
        assertTrue(badItem.errorMessage.orEmpty().contains("latest"))

        val validAicp = items[2]
        assertEquals(CatalogCategory.AICP, validAicp.categoryEnum)
        assertEquals("v0.1.0g", validAicp.version)
        assertEquals("non_visual_engine", validAicp.componentRole)
        assertTrue(validAicp.providesLayoutGeneration)
        assertEquals(
            listOf("aicp-bionic-wine@the412-v19-proton-11.0-3", "aicp-box64@hangover-11.16"),
            validAicp.requiredDependencies
        )
        assertEquals(DownloadContentStatus.AVAILABLE, validAicp.status)
        assertEquals(sampleSha, validAicp.sha256)

        // Verify tar.gz extractor extracts valid archives and blocks Zip-Slip
        val tgzFile = createTarGzArchive(
            tempFolder.newFile("sample_component.tar.gz"),
            mapOf("root_pkg/bin/wine" to "wine-elf".toByteArray())
        )
        val outDir = tempFolder.newFolder("tar_out")
        val extractor = CatalogExtractorRegistry.resolveForFile(tgzFile)!!
        val manifest = extractor.extractWithManifest(tgzFile, outDir)
        assertEquals("root_pkg", manifest.strippedRootDir)
        assertTrue(File(outDir, "bin/wine").isFile)

        val evilTgz = createTarGzArchive(
            tempFolder.newFile("evil_component.tar.gz"),
            mapOf("../../outside_tar.txt" to "bad".toByteArray())
        )
        var tarBlocked = false
        try {
            CatalogExtractorRegistry.resolveForFile(evilTgz)!!.extractWithManifest(evilTgz, tempFolder.newFolder("evil_tar_out"))
        } catch (e: Exception) {
            tarBlocked = e.message?.contains("Zip-Slip") == true
        }
        assertTrue("Tar.gz Zip-Slip traversal must be blocked", tarBlocked)
    }

    private fun createTarGzArchive(target: File, entries: Map<String, ByteArray>): File {
        java.util.zip.GZIPOutputStream(FileOutputStream(target)).use { gz ->
            entries.forEach { (path, content) ->
                val header = ByteArray(512)
                val nameBytes = path.toByteArray(StandardCharsets.UTF_8)
                System.arraycopy(nameBytes, 0, header, 0, minOf(nameBytes.size, 100))
                System.arraycopy("0000755\u0000".toByteArray(StandardCharsets.US_ASCII), 0, header, 100, 8)
                val sizeStr = String.format("%011o\u0000", content.size)
                System.arraycopy(sizeStr.toByteArray(StandardCharsets.US_ASCII), 0, header, 124, 12)
                header[156] = '0'.code.toByte()
                System.arraycopy("ustar\u0000".toByteArray(StandardCharsets.US_ASCII), 0, header, 257, 6)
                gz.write(header)
                gz.write(content)
                val rem = content.size % 512
                if (rem != 0) {
                    gz.write(ByteArray(512 - rem))
                }
            }
            gz.write(ByteArray(1024))
        }
        return target
    }

    @Test
    fun resolveApplicationContextSanity() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(ctx.packageName.isNotBlank())
    }

    private fun createZipArchive(target: File, entries: Map<String, ByteArray>): File {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return target
    }
}
